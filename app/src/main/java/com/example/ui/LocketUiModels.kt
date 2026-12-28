package com.example.ui

/**
 * M17: UI state/model types extracted from LocketViewModel.kt unchanged.
 */

enum class AppGateState { SETUP_REQUIRED, LOCKED, UNLOCKED }

/**
 * C-01: the setup step that may actually be shown. Steps 2+ (recovery key,
 * PIN, import — including the biometric offer shown on the PIN step) need
 * the in-memory DEK; after process death it is gone, so an incomplete setup
 * must restart from the account step (1) where sign-in regenerates the
 * recovery key. Persisting step 2/3 alone was a dead-end: setupPin always
 * failed and there was no back button.
 */
fun effectiveSetupStep(persistedStep: Int, setupCompleted: Boolean, hasDekInMemory: Boolean): Int {
    val step = persistedStep.coerceIn(0, 4)
    return if (!setupCompleted && !hasDekInMemory && step >= 2) 1 else step
}

data class SearchHit(
    val title: String,
    val subtitle: String,
    val moduleLabel: String,
    val targetRoute: String,
    /** M-07: the specific item the hit opens, not just its tab. */
    val targetId: String? = null
) {
    val deepLink: LocketDeepLink get() = LocketDeepLink.parse(targetRoute, targetId)
}

/**
 * M-06: per-tab UI state that must survive rotation and tab switches.
 * Held in the ViewModel (never in saved state), so drafts and filters are
 * still there when the user comes back — and secrets are never part of it:
 * vault secret drafts stay in the editor's plain `remember` only.
 */
data class LocketUiState(
    val accountingSubTab: Int = 0, // 0 = Bank Accounts, 1 = Other Assets
    val accountingQuery: String = "",
    val accountingDirFilter: String = "ALL",
    val accountsViewMode: String = "DECK",
    val selectedAccountId: String? = null,
    val focusedBankAccountId: String? = null,
    val notebookSubTab: Int = 0,
    val notesFilter: String = "ACTIVE",
    val notesQuery: String = "",
    val vaultFilterTab: String = "ALL",
    val vaultQuery: String = "",
    val globalSearchQuery: String = ""
)

data class AttentionItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val targetRoute: String,
    val isUrgent: Boolean = false
)
