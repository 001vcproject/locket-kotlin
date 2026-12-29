package com.example.ui

import com.example.core.data.BankTransactionEntity
import com.example.core.data.NoteEntity
import com.example.core.data.ReminderEntity
import com.example.core.data.VaultItemEntity
import com.example.core.util.Money
import com.example.core.util.PersianFormat
import com.example.modules.accounting.IranianBanks
import com.example.modules.notebook.ReminderKind

/**
 * C-06: pure matching for global search. The ViewModel feeds this from DAO
 * one-shot queries, never from WhileSubscribed StateFlows — those stay empty
 * until their tab is visited, which made Home search miss notes/vault items.
 * Vault secrets are never searched (title/username/website only).
 */
object GlobalSearch {

    fun search(
        query: String,
        transactions: List<BankTransactionEntity>,
        notes: List<NoteEntity>,
        reminders: List<ReminderEntity>,
        vaultItems: List<VaultItemEntity>,
        hideAmounts: Boolean
    ): List<SearchHit> {
        val q = PersianFormat.searchKey(query)
        if (q.isEmpty()) return emptyList()

        val txHits = transactions.filter {
            PersianFormat.searchKey(
                "${it.merchantOrCounterparty} ${it.reason} ${IranianBanks.byId(it.bankId).nameFa}"
            ).contains(q)
        }.take(8).map { tx ->
            SearchHit(
                tx.merchantOrCounterparty.ifBlank { IranianBanks.byId(tx.bankId).nameFa },
                Money.formatTomanFromRial(tx.amountRial, hideAmounts),
                "حسابداری",
                "accounting_tx",
                targetId = tx.id
            )
        }

        val noteHits = notes.filter {
            !it.trashed && PersianFormat.searchKey(it.title).contains(q)
        }.take(8).map { n ->
            SearchHit(n.title, if (n.noteType == "CHECKLIST") "چک‌لیست" else "یادداشت", "دفترچه", "notebook_note", targetId = n.id)
        }

        val reminderHits = reminders.filter {
            PersianFormat.searchKey("${it.title} ${it.notes}").contains(q)
        }.take(8).map { r ->
            SearchHit(r.title, ReminderKind.fromId(r.reminderType).labelFa, "یادآور", "notebook_reminder", targetId = r.id)
        }

        val activeVaultById = vaultItems.filter { !it.trashed && !it.deleted }.associateBy { it.id }
        val vaultHits = vaultItems.filter { item ->
            !item.trashed && !item.deleted && (
                PersianFormat.searchKey(item.title).contains(q) ||
                    PersianFormat.searchKey(item.usernameOrLabel).contains(q) ||
                    PersianFormat.searchKey(item.websiteOrApp).contains(q)
                )
        }.take(8).map { v ->
            val parent = activeVaultById[v.parentId]
            val subtitle = when (v.itemKind) {
                com.example.modules.vault.VaultItemKind.EMAIL -> "ایمیل"
                else -> listOfNotNull(
                    v.usernameOrLabel.ifBlank { v.websiteOrApp }.takeIf { it.isNotBlank() },
                    parent?.usernameOrLabel?.ifBlank { parent.title }?.takeIf { it.isNotBlank() }
                ).joinToString(" • ")
            }
            SearchHit(v.title, subtitle, "گاوصندوق", "vault_item", targetId = v.id)
        }

        return txHits + noteHits + reminderHits + vaultHits
    }
}
