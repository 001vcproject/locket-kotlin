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
        return items.filter { item ->
            PersianFormat.searchKey(item.title).contains(q) ||
                PersianFormat.searchKey(item.usernameOrLabel).contains(q) ||
                PersianFormat.searchKey(item.websiteOrApp).contains(q)
        }
    }

    /** Detects duplicate login entries by matching normalized website + username. */
    fun findDuplicateIds(items: List<VaultItemEntity>): Set<String> {
        val active = items.filter { !it.trashed && !it.deleted && it.itemKind == "LOGIN" }
        return active.groupBy {
            "${PersianFormat.searchKey(it.websiteOrApp)}|${PersianFormat.searchKey(it.usernameOrLabel)}"
        }.filter { (key, list) -> key != "|" && list.size > 1 }
            .values.flatten().map { it.id }.toSet()
    }

    fun decryptItem(entity: VaultItemEntity, dek: ByteArray): AppResult<DecryptedVaultItem> {
        val secretRes = CryptoEngine.decryptString(CipherPayload(entity.secretEncrypted, entity.secretIv), dek)
        val secret = secretRes.getOrNull() ?: return AppResult.Err(AppError.EncryptionFailed)
        // H-05: a present-but-undecryptable notes/meta payload is a failure,
        // never an empty fallback an edit could then save over the original.
        val notes = if (entity.notesEncrypted.isNotBlank()) {
            CryptoEngine.decryptString(CipherPayload(entity.notesEncrypted, entity.notesIv), dek)
                .getOrNull() ?: return AppResult.Err(AppError.EncryptionFailed)
        } else ""
        val totp = if (entity.itemKind == "TOTP") {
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

    suspend fun saveItem(
        accountId: String,
        dek: ByteArray,
        itemKind: String, // LOGIN, TOTP, TOKEN
        title: String,
        usernameOrLabel: String,
        websiteOrApp: String,
        secret: String,
        notes: String,
        totpAlgorithm: TotpAlgorithm = TotpAlgorithm.SHA1,
        totpDigits: Int = 6,
        totpPeriod: Int = 30,
        existing: VaultItemEntity? = null
    ): AppResult<VaultItemEntity> {
        if (title.trim().isEmpty()) {
            return AppResult.Err(AppError.Validation("عنوان مورد را وارد کنید."))
        }
        if (secret.isEmpty()) {
            return AppResult.Err(AppError.Validation("مقدار رمز یا کلید نمی‌تواند خالی باشد."))
        }
        if (itemKind == "TOTP" && TotpEngine.decodeBase32(secret) == null) {
            return AppResult.Err(AppError.Validation("کلید TOTP باید در قالب Base32 معتبر باشد."))
        }
        if (itemKind == "TOTP" && !TotpEngine.isSecretLongEnough(secret)) {
            return AppResult.Err(
                AppError.Validation("کلید TOTP بیش از حد کوتاه است (حداقل ۱۶ نویسه Base32).")
            )
        }

        val now = System.currentTimeMillis()
        val encSecret = CryptoEngine.encryptString(secret, dek)
        val encNotes = CryptoEngine.encryptString(notes.trim(), dek)
        val encMeta = if (itemKind == "TOTP") {
            val metaJson = JSONObject()
                .put("algorithm", totpAlgorithm.name)
                .put("digits", totpDigits)
                .put("period", totpPeriod)
                .put("issuer", websiteOrApp.trim())
                .toString()
            CryptoEngine.encryptString(metaJson, dek)
        } else null

        val entity = VaultItemEntity(
            id = existing?.id ?: UUID.randomUUID().toString(),
            accountId = accountId,
            itemKind = itemKind,
            title = title.trim(),
            usernameOrLabel = usernameOrLabel.trim(),
            websiteOrApp = websiteOrApp.trim(),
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
            vaultDao.upsertItem(entity)
            onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(entity))
            AppResult.Ok(entity)
        }
    }

    suspend fun toggleFavorite(item: VaultItemEntity) = atomic {
        val updated = item.copy(favorite = !item.favorite, updatedAt = System.currentTimeMillis(), version = item.version + 1)
        vaultDao.upsertItem(updated)
        onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(updated))
    }

    suspend fun moveToTrash(item: VaultItemEntity) = atomic {
        val updated = item.copy(trashed = true, trashedAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis(), version = item.version + 1)
        vaultDao.upsertItem(updated)
        onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(updated))
    }

    suspend fun restoreFromTrash(item: VaultItemEntity) = atomic {
        val updated = item.copy(trashed = false, trashedAt = null, updatedAt = System.currentTimeMillis(), version = item.version + 1)
        vaultDao.upsertItem(updated)
        onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(updated))
    }

    suspend fun deletePermanently(item: VaultItemEntity) = atomic {
        // M-04: keep a local tombstone (secret ciphertext wiped) instead of
        // hard-deleting, so an older remote copy cannot resurrect the item.
        val now = System.currentTimeMillis()
        val tombstone = item.copy(
            deleted = true, trashed = true, trashedAt = now,
            secretEncrypted = "", secretIv = "",
            totpMetaEncrypted = "", totpMetaIv = "",
            notesEncrypted = "", notesIv = "",
            updatedAt = now, version = item.version + 1
        )
        vaultDao.upsertItem(tombstone)
        onRecordChanged?.invoke(SyncRecordSerializer.fromVaultItem(tombstone))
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
