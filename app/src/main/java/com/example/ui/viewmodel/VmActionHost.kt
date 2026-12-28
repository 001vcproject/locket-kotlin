package com.example.ui.viewmodel

import android.app.Application
import com.example.R
import com.example.core.account.AccountProfile
import com.example.core.data.LocketSettings
import com.example.core.di.AppContainer
import com.example.modules.accounting.AccountingRepository
import com.example.modules.accounting.ImportProgress
import com.example.modules.notebook.NotebookRepository
import com.example.modules.vault.VaultRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

/**
 * M17: the narrow session surface the per-module action delegates
 * ([AccountingActions], [NotebookActions], [VaultActions],
 * [AccountAdminActions]) need from `LocketViewModel`.
 *
 * This is exactly the state those actions already touched when they lived
 * inside the ViewModel — no new capabilities, no behavior change. All
 * session-critical state (gate, PIN wrapping, DEK lifecycle, sync, backup,
 * sign-out) stays owned by the ViewModel itself; delegates only read the
 * active DEK and report back through these callbacks.
 */
interface VmActionHost {
    val container: AppContainer
    val settings: StateFlow<LocketSettings>

    /** The ViewModel scope; delegate work is cancelled with the ViewModel. */
    val scope: CoroutineScope

    fun application(): Application

    /** Resolve a string resource (M17: literal toasts moved to resources). */
    fun string(resId: Int): String

    fun emitToast(message: String)

    /** The in-memory DEK, or null while locked. Never persisted by delegates. */
    fun activeDek(): ByteArray?

    fun setImportProgress(progress: ImportProgress)

    fun removeLinkSuggestion(transactionId: String, debtId: String)

    fun setProfile(profile: AccountProfile?)

    suspend fun refreshProfileAndAdminState()

    // Shared "locked" guards, previously three private copies in the
    // ViewModel. Same toast, same null-repository semantics.
    fun requireAccountingRepo(): AccountingRepository? {
        val repo = container.accountingRepository
        if (repo == null) emitToast(string(R.string.toast_app_locked))
        return repo
    }

    fun requireNotebookRepo(): NotebookRepository? {
        val repo = container.notebookRepository
        if (repo == null) emitToast(string(R.string.toast_app_locked))
        return repo
    }

    fun requireVaultRepo(): VaultRepository? {
        val repo = container.vaultRepository
        if (repo == null) emitToast(string(R.string.toast_app_locked))
        return repo
    }
}
