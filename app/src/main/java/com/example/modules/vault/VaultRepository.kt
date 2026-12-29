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

    suspend fun reassignItemParent(item: VaultItemEntity, newParentId: String): AppResult<VaultItemEntity> {
        if (item.itemKind == VaultItemKind.EMAIL) {
            return AppResult.Err(AppError.Validation("ایمیل نمی‌تواند زیرمجموعه مورد دیگری باشد."))
        }
        if (newParentId == item.id) {
            return AppResult.Err(AppError.Validation("مورد نمی‌تواند والد خودش باشد."))
        }
        val now = System.currentTimeMillis()
        val updated = item.copy(
            parentId = newParentId,
            updatedAt = now,
            version = item.version + 1L
        )
        return atomic {
            vaultDao.upsertItem(updated)
            onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(updated))
            AppResult.Ok(updated)
        }
    }

    suspend fun toggleFavorite(item: VaultItemEntity) = atomic {
        val updated = item.copy(favorite = !item.favorite, updatedAt = System.currentTimeMillis(), version = item.version + 1)
        vaultDao.upsertItem(updated)
        onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(updated))
    }

    suspend fun moveToTrash(item: VaultItemEntity) = moveToTrashCascade(item)

    suspend fun moveToTrashCascade(item: VaultItemEntity): VaultCascadeCounts = atomic {
        val now = System.currentTimeMillis()
        val subtree = collectActiveSubtree(item.accountId, item)
        val targets = (listOf(item) + subtree).filter { !it.deleted && !it.trashed }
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
        VaultCascadeCounts(
            siteCount = desc.count { it.itemKind == VaultItemKind.LOGIN },
            fieldCount = desc.count { it.itemKind != VaultItemKind.LOGIN }
        )
    }

    suspend fun restoreFromTrash(item: VaultItemEntity) = restoreFromTrashCascade(item)

    suspend fun restoreFromTrashCascade(item: VaultItemEntity) = atomic {
        val now = System.currentTimeMillis()
        val batchTs = item.trashedAt
        val restoredRoot = item.copy(
            trashed = false,
            trashedAt = null,
            updatedAt = now,
            version = item.version + 1L
        )
        vaultDao.upsertItem(restoredRoot)
        onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(restoredRoot))

        if (batchTs != null) {
            val all = vaultDao.getVaultItemsOnce(item.accountId)
            val direct = all.filter { it.parentId == item.id && it.trashed && it.trashedAt == batchTs }
            val directIds = direct.map { it.id }.toSet()
            val grand = all.filter { it.parentId in directIds && it.trashed && it.trashedAt == batchTs }
            (direct + grand).forEach { child ->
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
        val direct = all.filter { it.parentId == item.id && !it.deleted }
        val directIds = direct.map { it.id }.toSet()
        val grand = all.filter { it.parentId in directIds && !it.deleted }
        val targets = (listOf(item) + direct + grand).distinctBy { it.id }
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

    private suspend fun collectActiveSubtree(accountId: String, root: VaultItemEntity): List<VaultItemEntity> {
        val all = vaultDao.getVaultItemsOnce(accountId)
        val direct = all.filter { it.parentId == root.id && !it.deleted }
        val directIds = direct.map { it.id }.toSet()
        val grand = all.filter { it.parentId in directIds && !it.deleted }
        return direct + grand
    }

    /**
     * Lossless, idempotent migration from flat Vault items (schema v7) to the
     * Email -> Extra Fields -> Linked Sites -> Site Fields hierarchy (v8).
     * - Legacy LOGINs with a valid email username are grouped under a deterministic
     *   EMAIL inbox (`vmail_<sha256>`). Existing deleted inbox tombstones are
     *   NEVER resurrected.
     * - Legacy TOKEN/TOTP items attach to a matching active EMAIL or unique
     *   matching site domain; anything ambiguous stays at parentId="" (reachable
     *   in the Unassigned section, never deleted or hidden).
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
                val providerLogin = logins.firstOrNull {
                    VaultHierarchyBuilder.isInboxProviderDomain(it.websiteOrApp, domain)
                }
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
                    updatedAt = now,
                    version = 1L
                )
                vaultDao.upsertItem(emailEntity)
                onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(emailEntity))
                allRows.add(emailEntity)
                allById[emailEntity.id] = emailEntity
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
                val idx = allRows.indexOfFirst { it.id == updated.id }
                if (idx >= 0) allRows[idx] = updated
                allById[updated.id] = updated
                changes++
            }
        }

        val activeSitesByDomain = allRows
            .filter {
                !it.deleted && !it.trashed &&
                    it.itemKind == VaultItemKind.LOGIN &&
                    VaultHierarchyBuilder.normalizeDomain(it.websiteOrApp).isNotBlank()
            }
            .groupBy { VaultHierarchyBuilder.normalizeDomain(it.websiteOrApp) }

        val legacyFields = allRows.filter {
            !it.deleted && !it.trashed &&
                (it.itemKind == VaultItemKind.TOKEN || it.itemKind == VaultItemKind.TOTP) &&
                it.parentId.isBlank()
        }

        legacyFields.forEach { field ->
            val emailMatch = if (VaultHierarchyBuilder.isValidEmail(field.usernameOrLabel)) {
                activeEmailsByAddr[VaultHierarchyBuilder.normalizeEmail(field.usernameOrLabel)]
            } else null

            val siteMatch = if (emailMatch == null) {
                val dom = VaultHierarchyBuilder.normalizeDomain(field.websiteOrApp)
                val matches = if (dom.isNotBlank()) activeSitesByDomain[dom].orEmpty() else emptyList()
                matches.singleOrNull()
            } else null

            val newParentId = emailMatch?.id ?: siteMatch?.id
            if (newParentId != null) {
                val updated = field.copy(
                    parentId = newParentId,
                    updatedAt = now,
                    version = field.version + 1L
                )
                vaultDao.upsertItem(updated)
                onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(updated))
                allById[updated.id] = updated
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
