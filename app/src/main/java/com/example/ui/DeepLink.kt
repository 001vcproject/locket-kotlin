package com.example.ui

/**
 * M-07: typed deep-link routes.
 *
 * Quick actions, attention items, global-search hits, alert-centre entries
 * and notifications used to pass a bare tab name ("accounting",
 * "notebook"), so the sub-tab and the specific item were always lost.
 * Every entry point now produces a [LocketDeepLink]; the ViewModel holds
 * the pending link, switches to its tab, and the destination screen
 * consumes it (selecting the sub-tab and opening the item).
 */
sealed interface LocketDeepLink {
    val tab: String

    data object Home : LocketDeepLink {
        override val tab: String = "home"
    }

    data object AccountingTransactions : LocketDeepLink {
        override val tab: String = "accounting"
    }

    /** Open the SMS import editor directly (quick action «پیامک»). */
    data object AccountingImport : LocketDeepLink {
        override val tab: String = "accounting"
    }

    data class AccountingTransaction(val transactionId: String) : LocketDeepLink {
        override val tab: String = "accounting"
    }

    data object AccountingAccounts : LocketDeepLink {
        override val tab: String = "accounting"
    }

    /** Review sub-tab: pending senders, discrepancies, review queue. */
    data object AccountingReview : LocketDeepLink {
        override val tab: String = "accounting"
    }

    data object AccountingReport : LocketDeepLink {
        override val tab: String = "accounting"
    }

    data object AccountingOtherAssets : LocketDeepLink {
        override val tab: String = "accounting"
    }

    data class NotebookNotes(
        val noteId: String? = null,
        val createNew: Boolean = false
    ) : LocketDeepLink {
        override val tab: String = "notebook"
    }

    data class NotebookReminders(
        val reminderId: String? = null,
        val createNew: Boolean = false
    ) : LocketDeepLink {
        override val tab: String = "notebook"
    }

    data class NotebookDebts(val debtId: String? = null) : LocketDeepLink {
        override val tab: String = "notebook"
    }

    data class Vault(val itemId: String? = null) : LocketDeepLink {
        override val tab: String = "vault"
    }

    data object Settings : LocketDeepLink {
        override val tab: String = "settings"
    }

    data object SettingsCategories : LocketDeepLink {
        override val tab: String = "settings"
    }

    companion object {
        /**
         * Parses the persisted route strings used by alerts
         * (`AppAlertEntity.targetRoute`/`targetId`), attention items and
         * notification intents into a typed link. Unknown routes fall
         * back to the closest tab instead of being dropped.
         */
        fun parse(route: String?, targetId: String? = null): LocketDeepLink =
            when (route) {
                "home" -> Home
                "accounting", "accounting_transactions" -> AccountingTransactions
                "accounting_import" -> AccountingImport
                "tx_detail", "accounting_tx" ->
                    targetId?.let { AccountingTransaction(it) } ?: AccountingTransactions
                "accounting_accounts" -> AccountingAccounts
                "accounting_senders", "accounting_discrepancies",
                "accounting_review" -> AccountingReview
                "accounting_report" -> AccountingReport
                "accounting_assets", "other_assets" -> AccountingOtherAssets
                "notebook", "notebook_notes" -> NotebookNotes(noteId = targetId)
                "notebook_note" -> NotebookNotes(noteId = targetId)
                "notebook_reminders", "notebook_reminder" ->
                    NotebookReminders(reminderId = targetId)
                "notebook_debts", "notebook_debt" -> NotebookDebts(debtId = targetId)
                "vault", "vault_item" -> Vault(itemId = targetId)
                "settings" -> Settings
                "settings_categories" -> SettingsCategories
                else -> when {
                    route?.startsWith("accounting") == true -> AccountingTransactions
                    route?.startsWith("notebook") == true -> NotebookNotes()
                    route?.startsWith("vault") == true -> Vault()
                    route?.startsWith("settings") == true -> Settings
                    else -> Home
                }
            }
    }
}
