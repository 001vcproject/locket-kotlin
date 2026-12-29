package com.example.ui.viewmodel

import com.example.R
import com.example.core.account.*
import com.example.core.data.*
import com.example.core.notifications.LocketNotifications
import com.example.core.util.*
import com.example.modules.accounting.*
import com.example.modules.notebook.*
import com.example.modules.vault.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Vault module actions extracted from LocketViewModel (M17). Behavior
 * unchanged, via [VmActionHost]. Secrets are never logged or toasted.
 */
class VaultActions(private val host: VmActionHost) {

    fun findDuplicateVaultIds(items: List<VaultItemEntity>): Set<String> =
        host.container.vaultRepository?.findDuplicateIds(items) ?: emptySet()

    fun searchVaultSafe(items: List<VaultItemEntity>, query: String): List<VaultItemEntity> =
        host.container.vaultRepository?.searchSafe(items, query) ?: items

    fun decryptVaultItemSafe(item: VaultItemEntity): DecryptedVaultItem? {
        val dek = host.activeDek() ?: return null
        val repo = host.container.vaultRepository ?: return null
        return repo.decryptItem(item, dek).getOrNull()
    }

    fun saveVaultEmail(
        email: String,
        label: String,
        password: String,
        notes: String,
        existing: VaultItemEntity? = null,
        onDone: (VaultItemEntity?, AppError?) -> Unit
    ) {
        val accId = host.settings.value.activeAccountId ?: return
        val dek = host.activeDek() ?: return
        val repo = host.container.vaultRepository ?: return
        host.scope.launch(Dispatchers.IO) {
            val res = repo.saveEmail(accId, dek, email, label, password, notes, existing)
            when (res) {
                is AppResult.Ok -> {
                    host.emitToast(host.string(R.string.toast_vault_saved))
                    onDone(res.value, null)
                }
                is AppResult.Err -> onDone(null, res.error)
            }
        }
    }

    fun saveVaultItem(
        itemKind: String,
        title: String,
        usernameOrLabel: String,
        websiteOrApp: String,
        secret: String,
        notes: String,
        algorithm: TotpAlgorithm = TotpAlgorithm.SHA1,
        digits: Int = 6,
        period: Int = 30,
        existing: VaultItemEntity? = null,
        parentId: String? = null,
        onDone: (AppError?) -> Unit
    ) {
        val accId = host.settings.value.activeAccountId ?: return
        val dek = host.activeDek() ?: return
        val repo = host.container.vaultRepository ?: return
        host.scope.launch(Dispatchers.IO) {
            val res = repo.saveItem(
                accId, dek, itemKind, title, usernameOrLabel, websiteOrApp, secret, notes, algorithm, digits, period, existing, parentId
            )
            when (res) {
                is AppResult.Ok -> {
                    host.emitToast(host.string(R.string.toast_vault_saved))
                    onDone(null)
                }
                is AppResult.Err -> onDone(res.error)
            }
        }
    }

    fun reassignVaultItemParent(item: VaultItemEntity, newParentId: String, onDone: (AppError?) -> Unit = {}) {
        val repo = host.container.vaultRepository ?: return
        host.scope.launch(Dispatchers.IO) {
            when (val res = repo.reassignItemParent(item, newParentId)) {
                is AppResult.Ok -> {
                    host.emitToast("انتقال مورد انجام شد.")
                    onDone(null)
                }
                is AppResult.Err -> onDone(res.error)
            }
        }
    }

    fun migrateVaultHierarchyIfNeeded() {
        val accId = host.settings.value.activeAccountId ?: return
        val dek = host.activeDek() ?: return
        val repo = host.container.vaultRepository ?: return
        host.scope.launch(Dispatchers.IO) {
            runCatching { repo.migrateLegacyItemsIfNeeded(accId, dek) }
        }
    }

    fun toggleVaultFav(item: VaultItemEntity) { host.scope.launch(Dispatchers.IO) { host.container.vaultRepository?.toggleFavorite(item) } }
    fun trashVaultItem(item: VaultItemEntity) { host.scope.launch(Dispatchers.IO) { host.container.vaultRepository?.moveToTrashCascade(item) } }
    fun restoreVaultItem(item: VaultItemEntity) { host.scope.launch(Dispatchers.IO) { host.container.vaultRepository?.restoreFromTrashCascade(item) } }
    fun deleteVaultForever(item: VaultItemEntity) { host.scope.launch(Dispatchers.IO) { host.container.vaultRepository?.deletePermanentlyCascade(item) } }

    fun copySecret(label: String, secret: String) {
        val repo = host.requireVaultRepo() ?: return
        repo.copySecretWithAutoClear(
            host.application(), label, secret, host.settings.value.clipboardClearSeconds
        )
        host.emitToast("کپی شد و پس از ${PersianFormat.formatInt(host.settings.value.clipboardClearSeconds)} ثانیه حافظه کلیپ‌بورد پاک‌سازی می‌شود.")
    }
}
