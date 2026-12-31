package com.example

import com.example.core.data.BankTransactionEntity
import com.example.core.data.CategoryEntity
import com.example.core.data.DebtEntity
import com.example.core.data.VaultItemEntity
import com.example.core.util.JalaliCalendar
import com.example.modules.accounting.CashflowForecastEngine
import com.example.modules.accounting.CategoryRule
import com.example.modules.accounting.CategoryRuleStore
import com.example.modules.accounting.MonthlyReport
import com.example.modules.accounting.MonthlyReportExporter
import com.example.ui.GlobalSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Phase2FunctionalityTest {

    @Test
    fun globalSearch_findsDebtsAndChecks_andNeverSearchesVaultSecrets() {
        val debts = listOf(
            DebtEntity(
                id = "debt-1",
                accountId = "acc-1",
                itemKind = "CHECK",
                direction = "I_OWE",
                personName = "احمد رضایی",
                title = "چک اجاره مغازه",
                totalAmountRial = 50_000_000L,
                paidAmountRial = 10_000_000L,
                dueJalaliYear = 1405,
                dueJalaliMonth = 9,
                dueJalaliDay = 25,
                checkNumberTail = "4821",
                note = "صیادی بنفش",
                status = "OPEN",
                createdAt = 1L,
                updatedAt = 1L
            )
        )
        val vault = listOf(
            VaultItemEntity(
                id = "v-1",
                accountId = "acc-1",
                itemKind = "EMAIL",
                title = "ایمیل شخصی",
                usernameOrLabel = "fake@example.test",
                websiteOrApp = "example.test",
                secretEncrypted = "ENCRYPTED_SUPER_SECRET_TOKEN_XYZ",
                secretIv = "iv",
                createdAt = 1L,
                updatedAt = 1L
            )
        )
        val hitsByPerson = GlobalSearch.search(
            query = "رضایی",
            transactions = emptyList(),
            notes = emptyList(),
            reminders = emptyList(),
            vaultItems = vault,
            hideAmounts = false,
            debts = debts
        )
        assertEquals(1, hitsByPerson.size)
        assertEquals("notebook_debt", hitsByPerson.first().targetRoute)
        assertEquals("debt-1", hitsByPerson.first().targetId)

        val hitsByTail = GlobalSearch.search(
            query = "4821",
            transactions = emptyList(),
            notes = emptyList(),
            reminders = emptyList(),
            vaultItems = vault,
            hideAmounts = false,
            debts = debts
        )
        assertEquals(1, hitsByTail.size)

        // Vault secret ciphertext must NEVER be matched.
        val secretHits = GlobalSearch.search(
            query = "SUPER_SECRET_TOKEN",
            transactions = emptyList(),
            notes = emptyList(),
            reminders = emptyList(),
            vaultItems = vault,
            hideAmounts = false,
            debts = debts
        )
        assertTrue(secretHits.isEmpty())
    }

    @Test
    fun categoryRuleStore_roundTripsJson_andMatchesNormalizedPersianKeywords() {
        val rules = listOf(
            CategoryRule(id = "r1", keyword = "اسنپ", categoryId = "cat-transport", enabled = true),
            CategoryRule(id = "r2", keyword = "دیجی‌کالا", categoryId = "cat-shopping", enabled = false)
        )
        val encoded = CategoryRuleStore.encode(rules)
        val decoded = CategoryRuleStore.parse(encoded)
        assertEquals(2, decoded.size)

        assertEquals(
            "cat-transport",
            CategoryRuleStore.matchCategoryId(decoded, merchant = "اسنپ فود تهران")
        )
        // Disabled rule must not match.
        assertNull(CategoryRuleStore.matchCategoryId(decoded, merchant = "فروشگاه دیجی‌کالا"))
        // Valid category filter rejects deleted category IDs.
        assertNull(
            CategoryRuleStore.matchCategoryId(
                decoded,
                merchant = "اسنپ",
                validCategoryIds = setOf("other-cat")
            )
        )
    }

    @Test
    fun csvExporter_includesUtf8Bom_andNeutralizesFormulaInjection() {
        val cell = MonthlyReportExporter.escapeCsvCell("=CMD|' /C calc'!A0")
        assertTrue(cell.startsWith("\"'="))

        val today = JalaliCalendar.today()
        val (mStart, _) = JalaliCalendar.monthBoundsMillis(today.year, today.month)
        val tx = BankTransactionEntity(
            id = "tx-1",
            accountId = "acc-1",
            bankAccountId = "ba-1",
            bankId = "melli",
            fingerprint = "fp-1",
            direction = "OUT",
            amountRial = 120_000L,
            resultingBalanceRial = 500_000L,
            feeRial = 0L,
            maskedTail = "1234",
            occurredAt = mStart + 3600_000L,
            arrivalAt = mStart + 3600_000L,
            txType = "PURCHASE",
            channel = "POS",
            merchantOrCounterparty = "+MALICIOUS_FORMULA",
            categoryId = "cat-1",
            senderAddress = "BANK",
            createdAt = 1L,
            updatedAt = 1L
        )
        val report = MonthlyReport(
            jalaliYear = today.year,
            jalaliMonth = today.month,
            incomeRial = 0L,
            expenseRial = 120_000L,
            netRial = -120_000L,
            prevMonthNetRial = 0L,
            feeRial = 0L,
            internalTransferRial = 0L,
            adjustmentRial = 0L,
            categoryBreakdown = emptyList(),
            dailyBreakdown = emptyList(),
            topMerchants = emptyList()
        )
        val csv = MonthlyReportExporter.buildCsvContent(
            report = report,
            transactions = listOf(tx),
            categories = listOf(CategoryEntity("cat-1", "acc-1", "خوراک", "EXPENSE", true, false, 0, 1L))
        )
        assertTrue(csv.startsWith("\uFEFF"))
        assertTrue(csv.contains("\"'+" + "MALICIOUS_FORMULA\""))
    }

    @Test
    fun cashflowForecast_detectsRecurringMonthlyBills_andProjectsEndOfMonthBalance() {
        val today = JalaliCalendar.today()
        val prev1 = JalaliCalendar.addMonths(today, -1)
        val prev2 = JalaliCalendar.addMonths(today, -2)
        val t1 = JalaliCalendar.monthBoundsMillis(prev2.year, prev2.month).first + 5L * 86_400_000L
        val t2 = JalaliCalendar.monthBoundsMillis(prev1.year, prev1.month).first + 5L * 86_400_000L
        val now = JalaliCalendar.monthBoundsMillis(today.year, today.month).first + 2L * 86_400_000L

        val txs = listOf(
            BankTransactionEntity(
                id = "r1", accountId = "acc-1", bankAccountId = "ba-1", bankId = "melli",
                fingerprint = "fp-r1", direction = "OUT", amountRial = 10_000_000L,
                resultingBalanceRial = 40_000_000L, feeRial = 0L, maskedTail = "1234",
                occurredAt = t1, arrivalAt = t1, txType = "TRANSFER", channel = "APP",
                merchantOrCounterparty = "اجاره خانه", senderAddress = "BANK",
                createdAt = t1, updatedAt = t1
            ),
            BankTransactionEntity(
                id = "r2", accountId = "acc-1", bankAccountId = "ba-1", bankId = "melli",
                fingerprint = "fp-r2", direction = "OUT", amountRial = 10_200_000L,
                resultingBalanceRial = 30_000_000L, feeRial = 0L, maskedTail = "1234",
                occurredAt = t2, arrivalAt = t2, txType = "TRANSFER", channel = "APP",
                merchantOrCounterparty = "اجاره خانه", senderAddress = "BANK",
                createdAt = t2, updatedAt = t2
            )
        )
        val debts = listOf(
            DebtEntity(
                id = "d-due", accountId = "acc-1", itemKind = "CHECK", direction = "I_OWE",
                personName = "شخص آزمایشی", title = "چک اقساط", totalAmountRial = 5_000_000L,
                paidAmountRial = 1_000_000L, dueJalaliYear = today.year, dueJalaliMonth = today.month,
                dueJalaliDay = today.day, status = "OPEN", createdAt = 1L, updatedAt = 1L
            )
        )
        val forecast = CashflowForecastEngine.computeForecast(
            currentBalanceRial = 50_000_000L,
            transactions = txs,
            debts = debts,
            targetYear = today.year,
            targetMonth = today.month,
            today = today,
            nowMillis = now
        )
        assertEquals(1, forecast.recurringBills.size)
        assertFalse(forecast.recurringBills.first().alreadyPaidThisMonth)
        assertEquals(10_100_000L, forecast.remainingRecurringRial)
        assertEquals(4_000_000L, forecast.dueDebtsAndChecksRial)
        assertEquals(35_900_000L, forecast.projectedEndOfMonthRial)
    }
}
