package com.example.modules.vault

import com.example.core.crypto.CryptoEngine
import com.example.core.data.VaultItemEntity
import com.example.core.util.PersianFormat

object VaultItemKind {
    const val EMAIL = "EMAIL"
    const val LOGIN = "LOGIN" // Legacy kind; auto-migrated to TOKEN on unlock/restore.
    const val TOTP = "TOTP"
    const val TOKEN = "TOKEN"

    fun labelFa(kind: String): String = when (kind) {
        EMAIL -> "ایمیل"
        LOGIN -> "فیلد / ورود قدیمی"
        TOTP -> "کد یک‌بارمصرف"
        TOKEN -> "توکن / فیلد امن"
        else -> "مورد امن"
    }
}

data class VaultInboxGroup(
    val email: VaultItemEntity,
    val extraFields: List<VaultItemEntity>
) {
    val displayEmail: String
        get() = email.usernameOrLabel.ifBlank { email.title }

    val totalFieldCount: Int
        get() = extraFields.size
}

data class VaultHierarchy(
    val inboxes: List<VaultInboxGroup>,
    val unassignedItems: List<VaultItemEntity>,
    val trashedItems: List<VaultItemEntity>
) {
    val totalActiveCount: Int
        get() = inboxes.sumOf { 1 + it.extraFields.size } + unassignedItems.size

    val totalEmailCount: Int
        get() = inboxes.size

    val totalFieldCount: Int
        get() = inboxes.sumOf { it.extraFields.size }
}

data class VaultCascadeCounts(
    val fieldCount: Int
) {
    val totalDescendants: Int get() = fieldCount
}

object VaultCopyFormatter {
    /**
     * Formats an email entry, its password, and every non-empty token/secret
     * field into a clean, readable plain-text bundle for one-tap Copy All.
     */
    fun formatEmailBundle(
        email: String,
        password: String,
        fields: List<Pair<String, String>>
    ): String = buildString {
        append("Email: ").append(email.trim())
        if (password.isNotEmpty()) {
            append('\n').append("Password: ").append(password)
        }
        fields.forEach { (label, value) ->
            if (value.isNotEmpty()) {
                val safeLabel = label.trim().ifBlank { "Token" }
                append('\n').append(safeLabel).append(": ").append(value)
            }
        }
    }
}

object VaultHierarchyBuilder {

    /**
     * Explicit "user detached this item" marker. Legacy pre-hierarchy rows
     * carry `parentId = ""` and are auto-grouped by the one-time legacy
     * migration on unlock/restore; an item the user deliberately moved to
     * «موارد بدون ایمیل» must NOT be re-attached by that migration, so the
     * detach action stores this sentinel instead of "". It syncs and backs
     * up like any other parentId and resolves to no parent in the builder.
     */
    const val UNASSIGNED_PARENT_ID = "__locket_unassigned__"

    fun isUnassignedParent(parentId: String): Boolean =
        parentId.isBlank() || parentId == UNASSIGNED_PARENT_ID

    private val EMAIL_REGEX = Regex(
        pattern = "^[A-Za-z0-9.!#\$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+\$"
    )

    private val PROVIDER_GROUPS = listOf(
        setOf("gmail.com", "google.com", "googlemail.com"),
        setOf("outlook.com", "hotmail.com", "live.com", "msn.com", "microsoft.com", "office.com"),
        setOf("yahoo.com", "ymail.com", "rocketmail.com"),
        setOf("icloud.com", "me.com", "mac.com", "apple.com"),
        setOf("proton.me", "protonmail.com", "pm.me"),
        setOf("zoho.com", "zohomail.com"),
        setOf("yandex.com", "yandex.ru", "ya.ru")
    )

    fun normalizeEmail(raw: String): String = raw.trim().lowercase()

    fun isValidEmail(raw: String): Boolean {
        val norm = normalizeEmail(raw)
        if (norm.length < 5 || norm.length > 254) return false
        return EMAIL_REGEX.matches(norm)
    }

    fun emailDomain(email: String): String {
        val norm = normalizeEmail(email)
        val at = norm.lastIndexOf('@')
        return if (at in 1 until norm.lastIndex) norm.substring(at + 1) else ""
    }

    fun normalizeDomain(raw: String): String {
        var cleaned = raw.trim().lowercase()
        if (cleaned.isEmpty()) return ""
        cleaned = cleaned.removePrefix("https://").removePrefix("http://")
        cleaned = cleaned.substringBefore('/').substringBefore('?').substringBefore('#')
        cleaned = cleaned.substringBefore(':')
        cleaned = cleaned.removePrefix("www.")
        return cleaned
    }

    fun isInboxProviderDomain(siteRaw: String, emailDom: String): Boolean {
        val siteDom = normalizeDomain(siteRaw)
        val emDom = normalizeDomain(emailDom)
        if (siteDom.isEmpty() || emDom.isEmpty()) return false
        if (siteDom == emDom || siteDom.endsWith(".$emDom")) return true
        return PROVIDER_GROUPS.any { group ->
            val siteMatches = group.any { g -> siteDom == g || siteDom.endsWith(".$g") }
            val emailMatches = group.any { g -> emDom == g || emDom.endsWith(".$g") }
            siteMatches && emailMatches
        }
    }

    /**
     * Deterministic ID for migrated EMAIL inbox rows so two devices migrating
     * the same legacy records converge to the same record ID.
     */
    fun deterministicEmailId(accountId: String, normalizedEmail: String): String {
        val digest = CryptoEngine.sha256Hex("locket-vault-email|$accountId|${normalizeEmail(normalizedEmail)}")
        return "vmail_${digest.take(24)}"
    }

    fun build(items: List<VaultItemEntity>): VaultHierarchy {
        val nonDeleted = items.filter { !it.deleted }
        val trashed = nonDeleted
            .filter { it.trashed }
            .sortedByDescending { it.trashedAt ?: it.updatedAt }
        val active = nonDeleted.filter { !it.trashed }

        val emails = active
            .filter { it.itemKind == VaultItemKind.EMAIL }
            .sortedWith(
                compareByDescending<VaultItemEntity> { it.favorite }
                    .thenBy { normalizeEmail(it.usernameOrLabel.ifBlank { it.title }) }
            )

        val childrenByParent = active
            .filter { it.parentId.isNotBlank() && it.itemKind != VaultItemKind.EMAIL }
            .groupBy { it.parentId }

        val placedIds = mutableSetOf<String>()

        val inboxes = emails.map { email ->
            placedIds.add(email.id)
            // Collect direct children plus any still-unmigrated nested grandchildren
            // (e.g. arriving from an older sync client or backup) so nothing is ever hidden.
            val allFields = mutableListOf<VaultItemEntity>()
            val queue = ArrayDeque<String>()
            queue.add(email.id)
            val visited = mutableSetOf(email.id)
            while (queue.isNotEmpty()) {
                val parentId = queue.removeFirst()
                for (child in childrenByParent[parentId].orEmpty()) {
                    if (visited.add(child.id)) {
                        allFields.add(child)
                        placedIds.add(child.id)
                        queue.add(child.id)
                    }
                }
            }
            val sortedFields = allFields.sortedWith(
                compareByDescending<VaultItemEntity> { it.favorite }
                    .thenBy { it.itemKind }
                    .thenBy { PersianFormat.searchKey(it.title) }
            )
            VaultInboxGroup(email = email, extraFields = sortedFields)
        }

        // Any active item not placed under a live EMAIL inbox (legacy parentId="" OR
        // orphaned because its parent was deleted/trashed on another device) stays
        // reachable here — never silently hidden or dropped.
        val unassigned = active
            .filter { it.id !in placedIds }
            .sortedWith(
                compareByDescending<VaultItemEntity> { it.favorite }
                    .thenBy { it.itemKind }
                    .thenByDescending { it.updatedAt }
            )

        return VaultHierarchy(
            inboxes = inboxes,
            unassignedItems = unassigned,
            trashedItems = trashed
        )
    }

    /** Matches ONLY title, usernameOrLabel, and websiteOrApp — NEVER secrets or notes! */
    fun matchesSafeQuery(item: VaultItemEntity, normalizedQuery: String): Boolean {
        if (normalizedQuery.isEmpty()) return true
        return PersianFormat.searchKey(item.title).contains(normalizedQuery) ||
            PersianFormat.searchKey(item.usernameOrLabel).contains(normalizedQuery) ||
            PersianFormat.searchKey(item.websiteOrApp).contains(normalizedQuery)
    }

    fun search(hierarchy: VaultHierarchy, query: String): VaultHierarchy {
        val q = PersianFormat.searchKey(query)
        if (q.isEmpty()) return hierarchy

        val filteredInboxes = hierarchy.inboxes.mapNotNull { inbox ->
            if (matchesSafeQuery(inbox.email, q)) {
                inbox
            } else {
                val matchedFields = inbox.extraFields.filter { matchesSafeQuery(it, q) }
                if (matchedFields.isNotEmpty()) {
                    inbox.copy(extraFields = matchedFields)
                } else {
                    null
                }
            }
        }

        val filteredUnassigned = hierarchy.unassignedItems.filter { matchesSafeQuery(it, q) }
        val filteredTrashed = hierarchy.trashedItems.filter { matchesSafeQuery(it, q) }

        return VaultHierarchy(
            inboxes = filteredInboxes,
            unassignedItems = filteredUnassigned,
            trashedItems = filteredTrashed
        )
    }

    /**
     * All non-deleted descendants of [rootId] at ANY depth (breadth-first,
     * cycle-safe) so cascade trash/delete always reaches every descendant
     * even if a deeper chain arrives via sync or an older backup.
     */
    fun descendantsOf(items: List<VaultItemEntity>, rootId: String): List<VaultItemEntity> {
        val live = items.filter { !it.deleted && it.id != rootId }
        val childrenByParent = live.groupBy { it.parentId }
        val result = mutableListOf<VaultItemEntity>()
        val seen = mutableSetOf(rootId)
        var frontier = listOf(rootId)
        while (frontier.isNotEmpty()) {
            val next = mutableListOf<String>()
            for (parentId in frontier) {
                for (child in childrenByParent[parentId].orEmpty()) {
                    if (seen.add(child.id)) {
                        result.add(child)
                        next.add(child.id)
                    }
                }
            }
            frontier = next
        }
        return result
    }

    fun countDescendants(items: List<VaultItemEntity>, root: VaultItemEntity): VaultCascadeCounts {
        return VaultCascadeCounts(fieldCount = descendantsOf(items, root.id).size)
    }

    /**
     * Resolves an item ID to the owning EMAIL inbox ID (or null if unassigned).
     */
    fun findOwningEmailId(items: List<VaultItemEntity>, itemId: String): String? {
        val byId = items.filter { !it.deleted && !it.trashed }.associateBy { it.id }
        var current = byId[itemId] ?: return null
        var hops = 0
        while (hops < 8) {
            if (current.itemKind == VaultItemKind.EMAIL) return current.id
            val next = byId[current.parentId] ?: return null
            current = next
            hops++
        }
        return null
    }
}
