package com.example.modules.vault

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import com.example.core.crypto.CipherPayload
import com.example.core.crypto.CryptoEngine
import com.example.core.data.LocketDatabase
import com.example.core.data.VaultDao
import com.example.core.data.runAtomicMutation
import com.example.core.data.VaultItemEntity
import com.example.core.sync.PlainSyncRecord
import com.example.core.sync.SyncRecordSerializer
import com.example.core.util.AppError
import com.example.core.util.AppResult
import com.example.core.util.PersianFormat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import org.json.JSONObject
import java.util.UUID

data class DecryptedVaultItem(
    val entity: VaultItemEntity,
    val secret: String,
    val notes: String,
    val totpConfig: TotpConfig? = null
)

class VaultRepository(
    private val vaultDao: VaultDao,
    private val appScope: CoroutineScope,
    private val onRecordChanged: (suspend (PlainSyncRecord) -> Unit)? = null,
    /**
     * Task B: wraps every mutation (data write + sync hook) in one Room
     * transaction. Production (AppContainer) always passes the open
     * encrypted database; null is only a DAO-only unit-test seam.
     */
    private val database: LocketDatabase? = null,
    /** Fired once after the outermost mutation transaction commits. */
    private val onTransactionCommitted: (suspend () -> Unit)? = null
) {
    private suspend fun <T> atomic(block: suspend () -> T): T =
        runAtomicMutation(database, onTransactionCommitted, block)
    private var clipboardClearJob: Job? = null

    fun observeItems(accountId: String): Flow<List<VaultItemEntity>> = vaultDao.observeVaultItems(accountId)

    /** Searches ONLY title, username/label, and website — NEVER searches secrets or TOTP keys! */
    fun searchSafe(items: List<VaultItemEntity>, query: String): List<VaultItemEntity> {
        val q = PersianFormat.searchKey(query)
        if (q.isEmpty()) return items
        return items.filter { VaultHierarchyBuilder.matchesSafeQuery(it, q) }
    }

    /** Detects duplicate login entries by matching normalized website + username. */
    fun findDuplicateIds(items: List<VaultItemEntity>): Set<String> {
        val active = items.filter { !it.trashed && !it.deleted && it.itemKind == VaultItemKind.LOGIN }
        return active.groupBy {
            "${PersianFormat.searchKey(it.websiteOrApp)}|${PersianFormat.searchKey(it.usernameOrLabel)}"
        }.filter { (key, list) -> key != "|" && list.size > 1 }
            .values.flatten().map { it.id }.toSet()
    }

    fun decryptItem(entity: VaultItemEntity, dek: ByteArray): AppResult<DecryptedVaultItem> {
        val secret = if (entity.secretEncrypted.isNotBlank()) {
            CryptoEngine.decryptString(CipherPayload(entity.secretEncrypted, entity.secretIv), dek)
                .getOrNull() ?: return AppResult.Err(AppError.EncryptionFailed)
        } else if (entity.itemKind == VaultItemKind.EMAIL) {
            ""
        } else {
            return AppResult.Err(AppError.EncryptionFailed)
        }
        // H-05: a present-but-undecryptable notes/meta payload is a failure,
        // never an empty fallback an edit could then save over the original.
        val notes = if (entity.notesEncrypted.isNotBlank()) {
            CryptoEngine.decryptString(CipherPayload(entity.notesEncrypted, entity.notesIv), dek)
                .getOrNull() ?: return AppResult.Err(AppError.EncryptionFailed)
        } else ""
        val totp = if (entity.itemKind == VaultItemKind.TOTP) {
            val metaStr = if (entity.totpMetaEncrypted.isNotBlank()) {
                CryptoEngine.decryptString(CipherPayload(entity.totpMetaEncrypted, entity.totpMetaIv), dek)
                    .getOrNull() ?: return AppResult.Err(AppError.EncryptionFailed)
            } else null
            val meta = metaStr?.let { runCatching { JSONObject(it) }.getOrNull() }
            // Unknown stored algorithm: fail loudly instead of silently
            // generating SHA1 codes that never match the issuer.
            val algorithm = TotpAlgorithm.fromString(meta?.optString("algorithm"))
                ?: return AppResult.Err(AppError.EncryptionFailed)
            TotpConfig(
                secretBase32 = secret,
                issuer = meta?.optString("issuer").orEmpty(),
                label = entity.usernameOrLabel,
                algorithm = algorithm,
                digits = meta?.optInt("digits", 6) ?: 6,
                periodSeconds = meta?.optInt("period", 30) ?: 30
            )
        } else null
        return AppResult.Ok(DecryptedVaultItem(entity, secret, notes, totp))
    }

    suspend fun saveEmail(
        accountId: String,
        dek: ByteArray,
        email: String,
        label: String,
        password: String,
        notes: String,
        existing: VaultItemEntity? = null
    ): AppResult<VaultItemEntity> {
        val normalized = VaultHierarchyBuilder.normalizeEmail(email)
        if (!VaultHierarchyBuilder.isValidEmail(normalized)) {
            return AppResult.Err(AppError.Validation("نشانی ایمیل معتبر وارد کنید."))
        }
        val effectiveTitle = label.trim().ifBlank { normalized }
        val domain = VaultHierarchyBuilder.emailDomain(normalized)
        return saveItem(
            accountId = accountId,
            dek = dek,
            itemKind = VaultItemKind.EMAIL,
            title = effectiveTitle,
            usernameOrLabel = normalized,
            websiteOrApp = domain,
            secret = password,
            notes = notes,
            parentId = "",
            existing = existing
        )
    }

    suspend fun saveItem(
        accountId: String,
        dek: ByteArray,
        itemKind: String, // EMAIL, LOGIN, TOTP, TOKEN
        title: String,
        usernameOrLabel: String,
        websiteOrApp: String,
        secret: String,
        notes: String,
        totpAlgorithm: TotpAlgorithm = TotpAlgorithm.SHA1,
        totpDigits: Int = 6,
        totpPeriod: Int = 30,
        existing: VaultItemEntity? = null,
        parentId: String? = null
    ): AppResult<VaultItemEntity> {
        val isEmail = itemKind == VaultItemKind.EMAIL
        val trimmedTitle = title.trim()
        val trimmedUser = if (isEmail) VaultHierarchyBuilder.normalizeEmail(usernameOrLabel) else usernameOrLabel.trim()
        val trimmedSite = if (isEmail && websiteOrApp.isBlank()) {
            VaultHierarchyBuilder.emailDomain(trimmedUser)
        } else {
            websiteOrApp.trim()
        }

        if (isEmail) {
            if (!VaultHierarchyBuilder.isValidEmail(trimmedUser)) {
                return AppResult.Err(AppError.Validation("نشانی ایمیل معتبر وارد کنید."))
            }
        } else if (trimmedTitle.isEmpty()) {
            return AppResult.Err(AppError.Validation("عنوان مورد را وارد کنید."))
        }

        if (!isEmail && secret.isEmpty()) {
            return AppResult.Err(AppError.Validation("مقدار رمز یا کلید نمی‌تواند خالی باشد."))
        }
        if (itemKind == VaultItemKind.TOTP && TotpEngine.decodeBase32(secret) == null) {
            return AppResult.Err(AppError.Validation("کلید TOTP باید در قالب Base32 معتبر باشد."))
        }
        if (itemKind == VaultItemKind.TOTP && !TotpEngine.isSecretLongEnough(secret)) {
            return AppResult.Err(
                AppError.Validation("کلید TOTP بیش از حد کوتاه است (حداقل ۱۶ نویسه Base32).")
            )
        }

        val resolvedParentId = when {
            isEmail -> ""
            // An explicit "" from the UI means the user chose «بدون ایمیل»;
            // store the detach sentinel so the legacy migration (which
            // auto-groups parentId="" rows on every unlock) never
            // re-attaches an item the user deliberately detached.
            parentId != null && parentId.isBlank() -> VaultHierarchyBuilder.UNASSIGNED_PARENT_ID
            parentId != null -> parentId
            else -> existing?.parentId.orEmpty()
        }

        val now = System.currentTimeMillis()
        val encSecret = CryptoEngine.encryptString(secret, dek)
        val encNotes = CryptoEngine.encryptString(notes.trim(), dek)
        val encMeta = if (itemKind == VaultItemKind.TOTP) {
            val metaJson = JSONObject()
                .put("algorithm", totpAlgorithm.name)
                .put("digits", totpDigits)
                .put("period", totpPeriod)
                .put("issuer", trimmedSite)
                .toString()
            CryptoEngine.encryptString(metaJson, dek)
        } else null

        val entity = VaultItemEntity(
            id = existing?.id ?: if (isEmail) {
                VaultHierarchyBuilder.deterministicEmailId(accountId, trimmedUser)
            } else {
                UUID.randomUUID().toString()
            },
            accountId = accountId,
            parentId = resolvedParentId,
            itemKind = itemKind,
            title = if (isEmail) trimmedTitle.ifBlank { trimmedUser } else trimmedTitle,
            usernameOrLabel = trimmedUser,
            websiteOrApp = trimmedSite,
            secretEncrypted = encSecret.ciphertextBase64,
            secretIv = encSecret.ivBase64,
            totpMetaEncrypted = encMeta?.ciphertextBase64.orEmpty(),
            totpMetaIv = encMeta?.ivBase64.orEmpty(),
            notesEncrypted = encNotes.ciphertextBase64,
            notesIv = encNotes.ivBase64,
            favorite = existing?.favorite ?: false,
            trashed = existing?.trashed ?: false,
            trashedAt = existing?.trashedAt,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
            version = (existing?.version ?: 0L) + 1L
        )
        return atomic {
            // Stale-snapshot guard: editing from an outdated copy (e.g. the
            // row changed via sync while the dialog was open) must never
            // silently overwrite the newer row with old field values.
            if (existing != null) {
                val current = vaultDao.findById(existing.id)
                if (current == null || current.version != existing.version) {
                    return@atomic AppResult.Err(
                        AppError.Validation("این مورد در جای دیگری تغییر کرده است؛ آن را ببندید و دوباره باز کنید.")
                    )
                }
                // Changing the kind of an item that still has children would
                // orphan them (e.g. a site with tokens becoming a token).
                // Converting TO an email inbox is safe: children stay valid.
                if (existing.itemKind != itemKind && !isEmail) {
                    val hasChildren = vaultDao.getVaultItemsIncludingDeleted(accountId)
                        .any { it.parentId == existing.id && !it.deleted }
                    if (hasChildren) {
                        return@atomic AppResult.Err(
                            AppError.Validation("این مورد زیرمجموعه دارد؛ ابتدا زیرمجموعه‌ها را منتقل کنید.")
                        )
                    }
                }
            }
            // Duplicate inbox guard: the deterministic-ID clash check below
            // misses an active inbox that was re-created with a fresh UUID
            // after its deterministic row was tombstoned, which would let
            // the same address be registered twice.
            if (isEmail) {
                val duplicate = vaultDao.getVaultItemsIncludingDeleted(accountId).any { row ->
                    row.itemKind == VaultItemKind.EMAIL && !row.deleted && row.id != entity.id &&
                        VaultHierarchyBuilder.normalizeEmail(
                            row.usernameOrLabel.ifBlank { row.title }
                        ) == trimmedUser
                }
                if (duplicate) {
                    return@atomic AppResult.Err(
                        AppError.Validation("این ایمیل قبلاً در گاوصندوق ثبت شده است (ممکن است در سطل زباله باشد).")
                    )
                }
            }
            // Parent validation only when the parent actually changes (or
            // the kind changes): editing an orphan whose parent was deleted
            // on another device stays possible without forcing a re-parent.
            val parentChanged = existing == null ||
                resolvedParentId != existing.parentId ||
                existing.itemKind != itemKind
            if (!isEmail && parentChanged) {
                validateParent(accountId, itemKind, resolvedParentId, entity.id)?.let {
                    return@atomic AppResult.Err(it)
                }
            }
            // If user intentionally re-creates an email whose deterministic ID was
            // previously tombstoned, start a fresh UUID so sync never hits a
            // stale tombstone version collision.
            val finalEntity = if (isEmail && existing == null) {
                val clash = vaultDao.findById(entity.id)
                when {
                    clash == null -> entity
                    clash.deleted -> entity.copy(id = UUID.randomUUID().toString())
                    else -> return@atomic AppResult.Err(AppError.Validation("این ایمیل قبلاً در گاوصندوق ثبت شده است."))
                }
            } else {
                entity
            }
            vaultDao.upsertItem(finalEntity)
            onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(finalEntity))
            AppResult.Ok(finalEntity)
        }
    }

    /**
     * Validates a proposed parent for [itemKind]: blank/sentinel (unassigned)
     * is always allowed; otherwise the parent must be a live (not deleted or
     * trashed) row of the SAME account with a kind that can own this item —
     * a site only under an email, a token/TOTP under an email or a site —
     * and must not create a cycle. Returns the error, or null when valid.
     */
    private suspend fun validateParent(
        accountId: String,
        itemKind: String,
        parentId: String,
        itemId: String
    ): AppError? {
        if (VaultHierarchyBuilder.isUnassignedParent(parentId)) return null
        if (parentId == itemId) {
            return AppError.Validation("مورد نمی‌تواند والد خودش باشد.")
        }
        val parent = vaultDao.findById(parentId)
            ?: return AppError.Validation("ایمیل یا سایت والد پیدا نشد.")
        if (parent.accountId != accountId || parent.deleted || parent.trashed) {
            return AppError.Validation("ایمیل یا سایت والد در دسترس نیست.")
        }
        val kindAllowed = when (itemKind) {
            VaultItemKind.LOGIN,
            VaultItemKind.TOKEN,
            VaultItemKind.TOTP -> parent.itemKind == VaultItemKind.EMAIL
            else -> false
        }
        if (!kindAllowed) {
            return AppError.Validation("این مورد فقط می‌تواند زیر یک ایمیل یا در «موارد بدون ایمیل» قرار گیرد.")
        }
        // Cycle guard against corrupt chains arriving via sync/backup.
        var cursor: VaultItemEntity? = parent
        var hops = 0
        while (cursor != null && hops < 16) {
            if (cursor.id == itemId) {
                return AppError.Validation("این انتقال چرخه در سلسله‌مراتب ایجاد می‌کند.")
            }
            val nextId = cursor.parentId
            cursor = if (VaultHierarchyBuilder.isUnassignedParent(nextId)) {
                null
            } else {
                vaultDao.findById(nextId)
            }
            hops++
        }
        return null
    }

    suspend fun reassignItemParent(item: VaultItemEntity, newParentId: String): AppResult<VaultItemEntity> {
        if (item.itemKind == VaultItemKind.EMAIL) {
            return AppResult.Err(AppError.Validation("ایمیل نمی‌تواند زیرمجموعه مورد دیگری باشد."))
        }
        if (newParentId == item.id) {
            return AppResult.Err(AppError.Validation("مورد نمی‌تواند والد خودش باشد."))
        }
        // Detaching stores the sentinel, not "", so the legacy migration
        // never re-attaches an item the user deliberately unassigned.
        val resolvedParentId = if (newParentId.isBlank()) {
            VaultHierarchyBuilder.UNASSIGNED_PARENT_ID
        } else {
            newParentId
        }
        return atomic {
            // Apply onto the freshest row so a stale UI snapshot cannot
            // revert a newer secret/notes edit made via sync.
            val current = vaultDao.findById(item.id)
            if (current == null || current.deleted) {
                return@atomic AppResult.Err(AppError.Validation("این مورد دیگر وجود ندارد."))
            }
            validateParent(current.accountId, current.itemKind, resolvedParentId, current.id)?.let {
                return@atomic AppResult.Err(it)
            }
            val updated = current.copy(
                parentId = resolvedParentId,
                updatedAt = System.currentTimeMillis(),
                version = current.version + 1L
            )
            vaultDao.upsertItem(updated)
            onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(updated))
            AppResult.Ok(updated)
        }
    }

    suspend fun toggleFavorite(item: VaultItemEntity) = atomic {
        // Fresh row first: toggling from a stale snapshot must not revert
        // newer field values that arrived via sync in the meantime.
        val current = vaultDao.findById(item.id) ?: item
        if (!current.deleted) {
            val updated = current.copy(
                favorite = !current.favorite,
                updatedAt = System.currentTimeMillis(),
                version = current.version + 1
            )
            vaultDao.upsertItem(updated)
            onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(updated))
        }
    }

    suspend fun moveToTrash(item: VaultItemEntity) = moveToTrashCascade(item)

    suspend fun moveToTrashCascade(item: VaultItemEntity): VaultCascadeCounts = atomic {
        val now = System.currentTimeMillis()
        // Fresh rows only: the passed snapshot may predate a sync edit, and
        // upserting it would revert the newer secret/notes.
        val all = vaultDao.getVaultItemsOnce(item.accountId)
        val root = all.firstOrNull { it.id == item.id } ?: item
        val subtree = VaultHierarchyBuilder.descendantsOf(all, root.id)
        val targets = (listOf(root) + subtree).filter { !it.deleted && !it.trashed }
        targets.forEach { target ->
            val updated = target.copy(
                trashed = true,
                trashedAt = now,
                updatedAt = now,
                version = target.version + 1L
            )
            vaultDao.upsertItem(updated)
            onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(updated))
        }
        val desc = targets.filter { it.id != item.id }
        VaultCascadeCounts(fieldCount = desc.size)
    }

    suspend fun restoreFromTrash(item: VaultItemEntity) = restoreFromTrashCascade(item)

    suspend fun restoreFromTrashCascade(item: VaultItemEntity) = atomic {
        val now = System.currentTimeMillis()
        val all = vaultDao.getVaultItemsOnce(item.accountId)
        val root = all.firstOrNull { it.id == item.id } ?: item
        val batchTs = root.trashedAt
        val restoredRoot = root.copy(
            trashed = false,
            trashedAt = null,
            updatedAt = now,
            version = root.version + 1L
        )
        vaultDao.upsertItem(restoredRoot)
        onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(restoredRoot))

        if (batchTs != null) {
            // Only the batch trashed together with the root comes back, at
            // any depth; separately-trashed descendants stay in the trash.
            VaultHierarchyBuilder.descendantsOf(all, root.id)
                .filter { it.trashed && it.trashedAt == batchTs }
                .forEach { child ->
                    val updated = child.copy(
                        trashed = false,
                        trashedAt = null,
                        updatedAt = now,
                        version = child.version + 1L
                    )
                    vaultDao.upsertItem(updated)
                    onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(updated))
                }
        }
    }

    suspend fun deletePermanently(item: VaultItemEntity) = deletePermanentlyCascade(item)

    suspend fun deletePermanentlyCascade(item: VaultItemEntity) = atomic {
        // M-04: keep local tombstones (secret ciphertexts wiped) instead of
        // hard-deleting, so older remote copies cannot resurrect the email or children.
        val now = System.currentTimeMillis()
        val all = vaultDao.getVaultItemsOnce(item.accountId)
        val root = all.firstOrNull { it.id == item.id } ?: item
        val targets = (listOf(root) + VaultHierarchyBuilder.descendantsOf(all, root.id))
            .distinctBy { it.id }
        targets.forEach { target ->
            val tombstone = target.copy(
                deleted = true,
                trashed = true,
                trashedAt = now,
                secretEncrypted = "",
                secretIv = "",
                totpMetaEncrypted = "",
                totpMetaIv = "",
                notesEncrypted = "",
                notesIv = "",
                updatedAt = now,
                version = target.version + 1L
            )
            vaultDao.upsertItem(tombstone)
            onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(tombstone))
        }
    }

    /**
     * Lossless, idempotent migration to the simplified Email -> Password +
     * Token/Extra Fields Vault model (no room schema change required).
     * 1. Legacy flat LOGINs (schema v7, parentId="") with a valid email
     *    username are grouped under a deterministic EMAIL inbox (`vmail_<sha256>`).
     *    Existing deleted/trashed inbox tombstones are NEVER resurrected.
     * 2. Every active legacy LOGIN linked site is converted in place to TOKEN
     *    directly under its owning active EMAIL (or UNASSIGNED_PARENT_ID if
     *    orphaned/detached), preserving all encrypted secrets/notes/labels.
     *    Any nested TOKEN/TOTP children under that LOGIN are moved up directly
     *    under the same owning EMAIL (or UNASSIGNED_PARENT_ID).
     * 3. Any remaining unattached TOKEN/TOTP with blank parentId attaches to a
     *    matching active EMAIL; anything else stays reachable in «موارد بدون ایمیل».
     */
    suspend fun migrateLegacyItemsIfNeeded(accountId: String, dek: ByteArray): Int = atomic {
        val allRows = vaultDao.getVaultItemsIncludingDeleted(accountId).toMutableList()
        val allById = allRows.associateBy { it.id }.toMutableMap()
        val activeEmailsByAddr = allRows
            .filter { !it.deleted && !it.trashed && it.itemKind == VaultItemKind.EMAIL }
            .associateBy { VaultHierarchyBuilder.normalizeEmail(it.usernameOrLabel.ifBlank { it.title }) }
            .toMutableMap()
        val now = System.currentTimeMillis()
        var changes = 0

        fun replaceInMemory(updated: VaultItemEntity) {
            val idx = allRows.indexOfFirst { it.id == updated.id }
            if (idx >= 0) allRows[idx] = updated else allRows.add(updated)
            allById[updated.id] = updated
        }

        // Step 1: Group legacy pre-hierarchy LOGINs (parentId="") under deterministic EMAIL inboxes.
        val legacyLogins = allRows.filter {
            !it.deleted && !it.trashed &&
                it.itemKind == VaultItemKind.LOGIN &&
                it.parentId.isBlank() &&
                VaultHierarchyBuilder.isValidEmail(it.usernameOrLabel)
        }

        val groupedByEmail = legacyLogins.groupBy { VaultHierarchyBuilder.normalizeEmail(it.usernameOrLabel) }
        for ((normalizedEmail, logins) in groupedByEmail) {
            val detId = VaultHierarchyBuilder.deterministicEmailId(accountId, normalizedEmail)
            val byDetId = allById[detId]
            // Never resurrect a tombstoned email inbox during migration.
            if (byDetId != null && byDetId.deleted) continue

            val existingActiveEmail = activeEmailsByAddr[normalizedEmail]
                ?: byDetId?.takeIf { !it.deleted && !it.trashed }

            val targetEmailId: String
            if (existingActiveEmail != null) {
                targetEmailId = existingActiveEmail.id
            } else {
                // If user trashed this deterministic inbox, don't auto-reattach behind their back.
                if (byDetId != null && byDetId.trashed) continue
                val domain = VaultHierarchyBuilder.emailDomain(normalizedEmail)
                val providerLogin = logins
                    .filter { VaultHierarchyBuilder.isInboxProviderDomain(it.websiteOrApp, domain) }
                    .minByOrNull { it.id }
                val emptyEnc = CryptoEngine.encryptString("", dek)
                val emailEntity = VaultItemEntity(
                    id = detId,
                    accountId = accountId,
                    parentId = "",
                    itemKind = VaultItemKind.EMAIL,
                    title = normalizedEmail,
                    usernameOrLabel = normalizedEmail,
                    websiteOrApp = domain,
                    secretEncrypted = providerLogin?.secretEncrypted ?: emptyEnc.ciphertextBase64,
                    secretIv = providerLogin?.secretIv ?: emptyEnc.ivBase64,
                    totpMetaEncrypted = "",
                    totpMetaIv = "",
                    notesEncrypted = providerLogin?.notesEncrypted.orEmpty(),
                    notesIv = providerLogin?.notesIv.orEmpty(),
                    favorite = false,
                    trashed = false,
                    trashedAt = null,
                    createdAt = logins.minOf { it.createdAt },
                    updatedAt = logins.maxOf { it.updatedAt },
                    version = 1L
                )
                vaultDao.upsertItem(emailEntity)
                onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(emailEntity))
                replaceInMemory(emailEntity)
                activeEmailsByAddr[normalizedEmail] = emailEntity
                targetEmailId = emailEntity.id
                changes++
            }

            logins.forEach { login ->
                val updated = login.copy(
                    parentId = targetEmailId,
                    updatedAt = now,
                    version = login.version + 1L
                )
                vaultDao.upsertItem(updated)
                onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(updated))
                replaceInMemory(updated)
                changes++
            }
        }

        // Step 2: Flatten every active LOGIN row into a TOKEN directly under its owning email
        // (or UNASSIGNED_PARENT_ID if orphaned/detached) and lift any nested children upward.
        fun resolveActiveEmailId(startParentId: String): String? {
            var curId = startParentId
            var hops = 0
            val seen = mutableSetOf<String>()
            while (!VaultHierarchyBuilder.isUnassignedParent(curId) && hops < 8 && seen.add(curId)) {
                val row = allById[curId] ?: return null
                if (row.deleted || row.trashed) return null
                if (row.itemKind == VaultItemKind.EMAIL) return row.id
                curId = row.parentId
                hops++
            }
            return null
        }

        val activeLogins = allRows.filter {
            !it.deleted && !it.trashed && it.itemKind == VaultItemKind.LOGIN
        }
        val activeLoginIds = activeLogins.map { it.id }.toSet()
        val domainToEmailIds = mutableMapOf<String, MutableSet<String>>()

        for (login in activeLogins) {
            val owningEmailId = resolveActiveEmailId(login.parentId)
            val flattenedParentId = owningEmailId ?: VaultHierarchyBuilder.UNASSIGNED_PARENT_ID
            val loginDomain = VaultHierarchyBuilder.normalizeDomain(login.websiteOrApp)
            if (owningEmailId != null && loginDomain.isNotEmpty()) {
                domainToEmailIds.getOrPut(loginDomain) { mutableSetOf() }.add(owningEmailId)
            }

            // Lift any non-deleted direct/nested children currently attached to this LOGIN up to the email.
            val directChildren = allRows.filter {
                !it.deleted && it.id != login.id && it.parentId == login.id && it.itemKind != VaultItemKind.EMAIL
            }
            for (child in directChildren) {
                val movedChild = child.copy(
                    parentId = flattenedParentId,
                    updatedAt = now,
                    version = child.version + 1L
                )
                vaultDao.upsertItem(movedChild)
                onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(movedChild))
                replaceInMemory(movedChild)
                changes++
            }

            val converted = login.copy(
                itemKind = VaultItemKind.TOKEN,
                parentId = flattenedParentId,
                title = login.title.ifBlank { login.websiteOrApp.ifBlank { login.usernameOrLabel } },
                updatedAt = now,
                version = login.version + 1L
            )
            vaultDao.upsertItem(converted)
            onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(converted))
            replaceInMemory(converted)
            changes++
        }

        // Also rescue any active TOKEN/TOTP whose parentId still references a trashed/deleted LOGIN.
        val orphanedUnderLogin = allRows.filter { row ->
            !row.deleted && !row.trashed &&
                row.itemKind != VaultItemKind.EMAIL &&
                row.parentId !in activeLoginIds &&
                allById[row.parentId]?.itemKind == VaultItemKind.LOGIN
        }
        for (orphan in orphanedUnderLogin) {
            val ownerId = resolveActiveEmailId(orphan.parentId)
            if (ownerId != null && ownerId != orphan.parentId) {
                val updated = orphan.copy(
                    parentId = ownerId,
                    updatedAt = now,
                    version = orphan.version + 1L
                )
                vaultDao.upsertItem(updated)
                onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(updated))
                replaceInMemory(updated)
                changes++
            }
        }

        // Step 3: Attach remaining unattached TOKEN/TOTP rows (blank parentId) to matching active EMAILs
        // either by explicit email address in usernameOrLabel or by unique domain from migrated logins.
        val legacyFields = allRows.filter {
            !it.deleted && !it.trashed &&
                (it.itemKind == VaultItemKind.TOKEN || it.itemKind == VaultItemKind.TOTP) &&
                it.parentId.isBlank()
        }

        legacyFields.forEach { field ->
            val emailMatch = if (VaultHierarchyBuilder.isValidEmail(field.usernameOrLabel)) {
                activeEmailsByAddr[VaultHierarchyBuilder.normalizeEmail(field.usernameOrLabel)]
            } else null

            val domainMatchId = if (emailMatch == null) {
                val fieldDomain = VaultHierarchyBuilder.normalizeDomain(field.websiteOrApp)
                val candidates = if (fieldDomain.isNotEmpty()) domainToEmailIds[fieldDomain].orEmpty() else emptySet()
                if (candidates.size == 1) candidates.single() else null
            } else null

            val targetEmailId = emailMatch?.id ?: domainMatchId
            if (targetEmailId != null) {
                val updated = field.copy(
                    parentId = targetEmailId,
                    updatedAt = now,
                    version = field.version + 1L
                )
                vaultDao.upsertItem(updated)
                onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(updated))
                replaceInMemory(updated)
                changes++
            }
        }
        changes
    }

    /**
     * Copies a secret using Android sensitive-clipboard protection and,
     * after [clearAfterSeconds], clears the clipboard ONLY if it still
     * holds exactly this secret. Previously it cleared unconditionally,
     * wiping whatever the user had copied since. If the current clip
     * cannot be read (background restrictions) or differs, it is left
     * untouched — never destroy the user's newer copy on a guess.
     */
    fun copySecretWithAutoClear(context: Context, label: String, secret: String, clearAfterSeconds: Int) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText(label, secret)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        clipboard.setPrimaryClip(clip)

        clipboardClearJob?.cancel()
        clipboardClearJob = appScope.launch(Dispatchers.IO) {
            delay(clearAfterSeconds.coerceIn(10, 60) * 1000L)
            withContext(Dispatchers.Main) {
                runCatching {
                    val current = clipboard.primaryClip
                        ?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)
                        ?.coerceToText(context)
                        ?.toString()
                    if (shouldClearClipboard(current, secret)) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            clipboard.clearPrimaryClip()
                        } else {
                            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                        }
                    }
                }
            }
        }
    }

    companion object {
        /** Clear only when the clipboard still holds exactly [copied]. */
        fun shouldClearClipboard(currentText: String?, copied: String): Boolean =
            currentText != null && currentText == copied
    }
}
