package com.example.modules.vault

import com.example.core.crypto.CryptoEngine
import com.example.core.data.VaultItemEntity
import com.example.core.util.PersianFormat

object VaultItemKind {
    const val EMAIL = "EMAIL"
    const val LOGIN = "LOGIN"
    const val TOTP = "TOTP"
    const val TOKEN = "TOKEN"

    fun labelFa(kind: String): String = when (kind) {
        EMAIL -> "ایمیل"
        LOGIN -> "سایت / ورود"
        TOTP -> "کد یک‌بارمصرف"
        TOKEN -> "توکن / فیلد امن"
        else -> "مورد امن"
    }
}

data class VaultSiteGroup(
    val site: VaultItemEntity,
    val extraFields: List<VaultItemEntity>
)

data class VaultInboxGroup(
    val email: VaultItemEntity,
    val extraFields: List<VaultItemEntity>,
    val sites: List<VaultSiteGroup>
) {
    val displayEmail: String
        get() = email.usernameOrLabel.ifBlank { email.title }

    val siteCount: Int
        get() = sites.size

    val totalFieldCount: Int
        get() = extraFields.size + sites.sumOf { it.extraFields.size }
}

data class VaultHierarchy(
    val inboxes: List<VaultInboxGroup>,
    val unassignedItems: List<VaultItemEntity>,
    val trashedItems: List<VaultItemEntity>
) {
    val totalActiveCount: Int
        get() = inboxes.sumOf { 1 + it.extraFields.size + it.sites.sumOf { s -> 1 + s.extraFields.size } } +
            unassignedItems.size

    val totalEmailCount: Int
        get() = inboxes.size

    val totalSiteCount: Int
        get() = inboxes.sumOf { it.sites.size }
}

data class VaultCascadeCounts(
    val siteCount: Int,
    val fieldCount: Int
) {
    val totalDescendants: Int get() = siteCount + fieldCount
}

object VaultHierarchyBuilder {

    /**
     * Explicit "user detached this item" marker. Legacy pre-hierarchy rows
     * carry `parentId = ""` and are auto-grouped by the one-time legacy
     * migration on every unlock; an item the user deliberately moved to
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
     * the same legacy LOGIN records converge to the same record ID.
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
            val directChildren = childrenByParent[email.id].orEmpty()
            val directSites = directChildren
                .filter { it.itemKind == VaultItemKind.LOGIN }
                .sortedWith(
                    compareByDescending<VaultItemEntity> { it.favorite }
                        .thenBy { PersianFormat.searchKey(it.title) }
                )
            val directExtraFields = directChildren
                .filter { it.itemKind != VaultItemKind.LOGIN }
                .sortedWith(
                    compareByDescending<VaultItemEntity> { it.favorite }
                        .thenBy { it.itemKind }
                        .thenBy { PersianFormat.searchKey(it.title) }
                )

            directExtraFields.forEach { placedIds.add(it.id) }

            val siteGroups = directSites.map { site ->
                placedIds.add(site.id)
                val siteChildren = childrenByParent[site.id]
                    .orEmpty()
                    .filter { it.itemKind != VaultItemKind.EMAIL }
                    .sortedWith(
                        compareByDescending<VaultItemEntity> { it.favorite }
                            .thenBy { it.itemKind }
                            .thenBy { PersianFormat.searchKey(it.title) }
                    )
                siteChildren.forEach { placedIds.add(it.id) }
                VaultSiteGroup(site = site, extraFields = siteChildren)
            }

            VaultInboxGroup(
                email = email,
                extraFields = directExtraFields,
                sites = siteGroups
            )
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
                val matchedDirectFields = inbox.extraFields.filter { matchesSafeQuery(it, q) }
                val matchedSites = inbox.sites.mapNotNull { siteGroup ->
                    if (matchesSafeQuery(siteGroup.site, q)) {
                        siteGroup
                    } else {
                        val matchedSiteFields = siteGroup.extraFields.filter { matchesSafeQuery(it, q) }
                        if (matchedSiteFields.isNotEmpty()) {
                            siteGroup.copy(extraFields = matchedSiteFields)
                        } else {
                            null
                        }
                    }
                }
                if (matchedDirectFields.isNotEmpty() || matchedSites.isNotEmpty()) {
                    inbox.copy(extraFields = matchedDirectFields, sites = matchedSites)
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
     * cycle-safe). The valid hierarchy is email > site > field, but a
     * deeper chain can arrive via sync/backup from a corrupt or future
     * client; cascade trash/delete must still reach every descendant
     * instead of leaving the deeper rows behind as orphans.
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
        val allDesc = descendantsOf(items, root.id)
        return VaultCascadeCounts(
            siteCount = allDesc.count { it.itemKind == VaultItemKind.LOGIN },
            fieldCount = allDesc.count { it.itemKind != VaultItemKind.LOGIN }
        )
    }

    /**
     * Resolves an item ID to the owning EMAIL inbox ID (or null if unassigned).
     */
    fun findOwningEmailId(items: List<VaultItemEntity>, itemId: String): String? {
        val byId = items.filter { !it.deleted && !it.trashed }.associateBy { it.id }
        var current = byId[itemId] ?: return null
        var hops = 0
        while (hops < 4) {
            if (current.itemKind == VaultItemKind.EMAIL) return current.id
            val next = byId[current.parentId] ?: return null
            current = next
            hops++
        }
        return null
    }

    /**
     * Resolves an item ID to the owning linked LOGIN site ID (when item is a site or child field of a site).
     */
    fun findOwningSiteId(items: List<VaultItemEntity>, itemId: String): String? {
        val byId = items.filter { !it.deleted && !it.trashed }.associateBy { it.id }
        val current = byId[itemId] ?: return null
        if (current.itemKind == VaultItemKind.LOGIN && byId[current.parentId]?.itemKind == VaultItemKind.EMAIL) {
            return current.id
        }
        val parent = byId[current.parentId] ?: return null
        if (parent.itemKind == VaultItemKind.LOGIN && byId[parent.parentId]?.itemKind == VaultItemKind.EMAIL) {
            return parent.id
        }
        return null
    }
}
