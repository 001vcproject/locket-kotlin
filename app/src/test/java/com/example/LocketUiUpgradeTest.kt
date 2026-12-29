package com.example

import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import com.example.core.data.BankAccountEntity
import com.example.core.data.BankTransactionEntity
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.core.util.Money
import com.example.ui.components.GroupedListRowCard
import com.example.ui.components.GroupedRowPosition
import com.example.ui.components.LocketAmountField
import com.example.ui.components.LocketCodeField
import com.example.ui.components.LocketDateField
import com.example.ui.components.LocketListRow
import com.example.ui.components.TomanGroupingVisualTransformation
import com.example.ui.components.formatTomanMagnitudeFa
import com.example.ui.screens.BankAccountDetailView
import com.example.ui.screens.BankAccountsOverviewSection
import com.example.ui.screens.computeAccountShares
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocketMotion
import com.example.ui.theme.LocketTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w360dp-h800dp")
class LocketUiUpgradeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleAccount(
        id: String,
        bankId: String = "mellat",
        name: String = "حساب اصلی",
        tail: String = "1234",
        balanceRial: Long = 10_000_000L,
        includeInTotal: Boolean = true,
        hidden: Boolean = false
    ) = BankAccountEntity(
        id = id,
        accountId = "acc-1",
        bankId = bankId,
        displayName = name,
        maskedTail = tail,
        latestBalanceRial = balanceRial,
        latestBalanceAt = System.currentTimeMillis(),
        includeInTotal = includeInTotal,
        hidden = hidden,
        createdAt = 1L,
        updatedAt = 1L
    )

    // --- Pure unit tests ---

    @Test
    fun `TomanGroupingVisualTransformation formats digits and maps offsets bidirectionally`() {
        val vt = TomanGroupingVisualTransformation()

        val empty = vt.filter(AnnotatedString(""))
        assertEquals("", empty.text.text)

        val latin = vt.filter(AnnotatedString("1234567"))
        assertEquals("۱٬۲۳۴٬۵۶۷", latin.text.text)
        // Check every original offset round-trips cleanly within bounds
        for (i in 0..7) {
            val trans = latin.offsetMapping.originalToTransformed(i)
            assertTrue("trans=$trans out of range", trans in 0..latin.text.length)
            val orig = latin.offsetMapping.transformedToOriginal(trans)
            assertEquals("Round-trip failed for offset $i", i, orig)
        }
        assertEquals(0, latin.offsetMapping.originalToTransformed(0))
        // After '۱' (offset 1), separator '٬' is at index 1 so offset 1 maps to index 2 (just before '۲')
        assertEquals(2, latin.offsetMapping.originalToTransformed(1))
        assertEquals(1, latin.offsetMapping.transformedToOriginal(1))
        assertEquals(1, latin.offsetMapping.transformedToOriginal(2))
        assertEquals(latin.text.length, latin.offsetMapping.originalToTransformed(7))

        val persian = vt.filter(AnnotatedString("۲۵۰۰۰"))
        assertEquals("۲۵٬۰۰۰", persian.text.text)

        val arabic = vt.filter(AnnotatedString("١٥٠٠"))
        assertEquals("۱٬۵۰۰", arabic.text.text)

        // Invalid non-digit input is passed through unchanged
        val invalid = vt.filter(AnnotatedString("12a34"))
        assertEquals("12a34", invalid.text.text)
    }

    @Test
    fun `formatTomanMagnitudeFa formats scales clearly`() {
        assertEquals("", formatTomanMagnitudeFa(0L))
        assertEquals("", formatTomanMagnitudeFa(-500L))
        assertEquals("۷۵۰ تومان", formatTomanMagnitudeFa(750L))
        assertEquals("۲۵۰ هزار تومان", formatTomanMagnitudeFa(250_000L))
        assertEquals("۲ میلیون و ۵۰۰ هزار تومان", formatTomanMagnitudeFa(2_500_000L))
        assertEquals("۱ میلیارد و ۳۰۰ میلیون تومان", formatTomanMagnitudeFa(1_300_000_000L))
    }

    @Test
    fun `computeAccountShares includes only visible included positive accounts`() {
        val accs = listOf(
            sampleAccount("a1", balanceRial = 75_000_000L, includeInTotal = true, hidden = false),
            sampleAccount("a2", balanceRial = 25_000_000L, includeInTotal = true, hidden = false),
            sampleAccount("a3", balanceRial = 50_000_000L, includeInTotal = false, hidden = false),
            sampleAccount("a4", balanceRial = 99_000_000L, includeInTotal = true, hidden = true),
            sampleAccount("a5", balanceRial = 0L, includeInTotal = true, hidden = false)
        )
        val shares = computeAccountShares(accs)
        assertEquals(75, shares["a1"])
        assertEquals(25, shares["a2"])
        assertEquals(null, shares["a3"])
        assertEquals(null, shares["a4"])
        assertEquals(null, shares["a5"])
        assertTrue(computeAccountShares(listOf(sampleAccount("z", balanceRial = 0L))).isEmpty())
    }

    @Test
    fun `GroupedRowPosition maps single first middle last accurately`() {
        assertEquals(GroupedRowPosition.SINGLE, GroupedRowPosition.forIndex(0, 1))
        assertEquals(GroupedRowPosition.FIRST, GroupedRowPosition.forIndex(0, 3))
        assertEquals(GroupedRowPosition.MIDDLE, GroupedRowPosition.forIndex(1, 3))
        assertEquals(GroupedRowPosition.LAST, GroupedRowPosition.forIndex(2, 3))
    }

    @Test
    fun `LocketMotion returns SnapSpec when reduced motion disables animations`() {
        assertTrue(LocketMotion.fluidSpring<Float>(enabled = false) is SnapSpec)
        assertTrue(LocketMotion.pillSlideSpring<Float>(enabled = false) is SnapSpec)
        assertTrue(LocketMotion.bouncySpring<Float>(enabled = false) is SnapSpec)
        assertTrue(LocketMotion.snappySpring<Float>(enabled = false) is SnapSpec)
        assertTrue(LocketMotion.deckSpring<Float>(enabled = false) is SnapSpec)
        assertTrue(LocketMotion.pressSpring<Float>(enabled = false) is SnapSpec)
        assertTrue(LocketMotion.slideOffsetSpring(enabled = false) is SnapSpec)
        assertTrue(LocketMotion.smoothTween<Float>(enabled = false) is SnapSpec)
        assertTrue(LocketMotion.exitTween<Float>(enabled = false) is SnapSpec)

        assertTrue(LocketMotion.fluidSpring<Float>(enabled = true) is SpringSpec)
        assertTrue(LocketMotion.smoothTween<Float>(enabled = true) is TweenSpec)
    }

    // --- Compose UI tests ---

    @Test
    fun `BankAccountsOverviewSection empty state shows flagship empty message`() {
        composeRule.setContent {
            LocketTheme {
                CompositionLocalProvider(LocalAnimationsEnabled provides false) {
                    BankAccountsOverviewSection(
                        accounts = emptyList(),
                        transactions = emptyList(),
                        categories = emptyList(),
                        hideAmounts = false,
                        query = "",
                        dirFilter = "ALL",
                        selectedAccountId = null,
                        onQueryChange = {},
                        onDirFilterChange = {},
                        onSelectAccountInDeck = {},
                        onOpenAccountDetail = {},
                        onSelectTransaction = {},
                        onEditAccount = {}
                    )
                }
            }
        }
        composeRule.onNodeWithText("حساب بانکی ثبت نشده است").assertIsDisplayed()
        composeRule.onNodeWithText("همه تراکنش‌ها").assertIsDisplayed()
    }

    @Test
    fun `BankAccountsOverviewSection single account renders spatial card without pager`() {
        val acc = sampleAccount("single", bankId = "mellat", name = "ملت جاری", tail = "4321", balanceRial = 25_000_000L)
        composeRule.setContent {
            LocketTheme {
                CompositionLocalProvider(LocalAnimationsEnabled provides false) {
                    BankAccountsOverviewSection(
                        accounts = listOf(acc),
                        transactions = emptyList(),
                        categories = emptyList(),
                        hideAmounts = false,
                        query = "",
                        dirFilter = "ALL",
                        selectedAccountId = "single",
                        onQueryChange = {},
                        onDirFilterChange = {},
                        onSelectAccountInDeck = {},
                        onOpenAccountDetail = {},
                        onSelectTransaction = {},
                        onEditAccount = {}
                    )
                }
            }
        }
        composeRule.onNodeWithTag("bank_deck_card_single").assertIsDisplayed()
        composeRule.onNodeWithTag("accounts_deck_pager").assertDoesNotExist()
        composeRule.onNodeWithTag("wallet_ribbon_stack").assertDoesNotExist()
    }

    @Test
    fun `BankAccountsOverviewSection has swipe-only deck opens card detail and shows hidden dialog`() {
        val a1 = sampleAccount("a1", bankId = "mellat", name = "ملت حقوق", tail = "1111", balanceRial = 80_000_000L)
        val a2 = sampleAccount("a2", bankId = "saman", name = "سامان پس‌انداز", tail = "2222", balanceRial = 20_000_000L)
        val h1 = sampleAccount("h1", bankId = "melli", name = "ملی مخفی", tail = "9999", balanceRial = 5_000_000L, hidden = true)
        val txNow = System.currentTimeMillis()
        val tx1 = BankTransactionEntity("t1", "acc-1", "a1", "mellat", "fp1", "OUT", 1_000_000L, 80_000_000L, merchantOrCounterparty = "خرید فروشگاه", occurredAt = txNow, arrivalAt = txNow, txType = "PURCHASE", channel = "POS", createdAt = txNow, updatedAt = txNow)
        var openedId: String? = null

        composeRule.setContent {
            LocketTheme {
                CompositionLocalProvider(LocalAnimationsEnabled provides false) {
                    BankAccountsOverviewSection(
                        accounts = listOf(a1, a2, h1),
                        transactions = listOf(tx1),
                        categories = emptyList(),
                        hideAmounts = false,
                        query = "",
                        dirFilter = "ALL",
                        selectedAccountId = "a1",
                        onQueryChange = {},
                        onDirFilterChange = {},
                        onSelectAccountInDeck = {},
                        onOpenAccountDetail = { openedId = it.id },
                        onSelectTransaction = {},
                        onEditAccount = {}
                    )
                }
            }
        }
        composeRule.onNodeWithTag("accounts_wallet_stack").assertIsDisplayed()
        composeRule.onNodeWithTag("wallet_ribbon_stack").assertDoesNotExist()
        composeRule.onNodeWithTag("accounts_mode_LIST").assertDoesNotExist()
        composeRule.onNodeWithText("خرید فروشگاه").assertIsDisplayed()

        composeRule.onNodeWithTag("bank_deck_card_a1").performClick()
        assertEquals("a1", openedId)

        // Open hidden accounts dialog from compact trigger chip
        composeRule.onNodeWithTag("open_hidden_accounts").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("ملی مخفی").assertIsDisplayed()
    }

    @Test
    fun `BankAccountDetailView shows only tapped account transactions`() {
        val now = System.currentTimeMillis()
        val a1 = sampleAccount("a1", bankId = "mellat", name = "ملت", tail = "1234", balanceRial = 50_000_000L)
        val a2 = sampleAccount("a2", bankId = "saman", name = "سامان", tail = "5678", balanceRial = 50_000_000L)
        val tx1 = BankTransactionEntity("t1", "acc-1", "a1", "mellat", "fp1", "OUT", 1_000_000L, 50_000_000L, merchantOrCounterparty = "نانوایی سنگک", occurredAt = now, arrivalAt = now, txType = "PURCHASE", channel = "POS", createdAt = now, updatedAt = now)
        val tx2 = BankTransactionEntity("t2", "acc-1", "a2", "saman", "fp2", "IN", 9_000_000L, 50_000_000L, merchantOrCounterparty = "تراکنش حساب دیگر", occurredAt = now, arrivalAt = now, txType = "TRANSFER", channel = "BANK", createdAt = now, updatedAt = now)
        composeRule.setContent {
            LocketTheme {
                CompositionLocalProvider(LocalAnimationsEnabled provides false) {
                    BankAccountDetailView(
                        account = a1,
                        allAccounts = listOf(a1, a2),
                        transactions = listOf(tx1, tx2),
                        categories = emptyList(),
                        hideAmounts = false,
                        onBack = {},
                        onEdit = {},
                        onSelectTransaction = {}
                    )
                }
            }
        }
        composeRule.onNodeWithTag("bank_account_detail_view").assertIsDisplayed()
        composeRule.onNodeWithText("نانوایی سنگک").assertIsDisplayed()
        composeRule.onNodeWithText("تراکنش حساب دیگر").assertDoesNotExist()
    }

    @Test
    fun `BankAccountDetailView flips the card and copies a detail`() {
        val account = sampleAccount("a1", bankId = "mellat", name = "ملت", tail = "1234", balanceRial = 50_000_000L)
            .copy(cardNumber = "6037000011112222", cvv2 = "123")
        var copied: String? = null
        composeRule.setContent {
            LocketTheme {
                CompositionLocalProvider(LocalAnimationsEnabled provides false) {
                    BankAccountDetailView(
                        account = account,
                        allAccounts = listOf(account),
                        transactions = emptyList(),
                        categories = emptyList(),
                        hideAmounts = false,
                        onBack = {},
                        onEdit = {},
                        onSelectTransaction = {},
                        onCopy = { _, value -> copied = value }
                    )
                }
            }
        }
        composeRule.onNodeWithTag("bank_card_back", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("account_detail_card").performClick()
        composeRule.onNodeWithTag("bank_card_back", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("شماره کارت").performClick()
        assertEquals("6037000011112222", copied)
    }

    @Test
    fun `BankAccountsOverviewSection hideAmounts masks balances and hides percentage share`() {
        val a1 = sampleAccount("a1", bankId = "mellat", name = "ملت", tail = "1234", balanceRial = 50_000_000L)
        val a2 = sampleAccount("a2", bankId = "saman", name = "سامان", tail = "5678", balanceRial = 50_000_000L)
        val realText = Money.formatTomanFromRial(50_000_000L, hideAmounts = false)
        composeRule.setContent {
            LocketTheme {
                CompositionLocalProvider(LocalAnimationsEnabled provides false) {
                    BankAccountsOverviewSection(
                        accounts = listOf(a1, a2),
                        transactions = emptyList(),
                        categories = emptyList(),
                        hideAmounts = true,
                        query = "",
                        dirFilter = "ALL",
                        selectedAccountId = "a1",
                        onQueryChange = {},
                        onDirFilterChange = {},
                        onSelectAccountInDeck = {},
                        onOpenAccountDetail = {},
                        onSelectTransaction = {},
                        onEditAccount = {}
                    )
                }
            }
        }
        composeRule.onNodeWithText(realText, substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("۵۰٪ از کل", substring = true).assertDoesNotExist()
    }

    @Test
    fun `LocketAmountField displays magnitude readout error and preset chip`() {
        var amount = ""
        composeRule.setContent {
            LocketTheme {
                CompositionLocalProvider(LocalAnimationsEnabled provides false) {
                    var value by remember { mutableStateOf("") }
                    LocketAmountField(
                        value = value,
                        onValueChange = { value = it; amount = it },
                        label = "مبلغ پرداخت",
                        errorText = if (value == "abc") "عدد نامعتبر" else null,
                        quickPresetsToman = listOf("کل مانده" to 2_500_000L),
                        testTag = "test_amount_field"
                    )
                }
            }
        }
        composeRule.onNodeWithText("کل مانده").performClick()
        composeRule.waitForIdle()
        assertEquals("2500000", amount)
        composeRule.onNodeWithText("۲ میلیون و ۵۰۰ هزار تومان").assertIsDisplayed()
    }

    @Test
    fun `LocketCodeField digitsOnly converts Persian digits and enforces maxLength`() {
        var captured = ""
        composeRule.setContent {
            LocketTheme {
                CompositionLocalProvider(LocalAnimationsEnabled provides false) {
                    var value by remember { mutableStateOf("") }
                    LocketCodeField(
                        value = value,
                        onValueChange = { value = it; captured = it },
                        label = "۴ رقم آخر چک",
                        digitsOnly = true,
                        maxLength = 4,
                        testTag = "test_code_field"
                    )
                }
            }
        }
        composeRule.onNodeWithTag("test_code_field").performTextInput("۱۲ab۳۴۵۶")
        composeRule.waitForIdle()
        assertEquals("1234", captured)
    }

    @Test
    fun `LocketDateField shows formatted Jalali date and today badge`() {
        val today: JalaliDate = JalaliCalendar.today()
        composeRule.setContent {
            LocketTheme {
                CompositionLocalProvider(LocalAnimationsEnabled provides false) {
                    LocketDateField(label = "تاریخ سررسید", date = today, onClick = {})
                }
            }
        }
        composeRule.onNodeWithText("تاریخ سررسید").assertIsDisplayed()
        composeRule.onNodeWithText(today.formatLong()).assertIsDisplayed()
        composeRule.onNodeWithText("امروز").assertIsDisplayed()
    }

    @Test
    fun `GroupedListRowCard renders all grouped positions cleanly`() {
        composeRule.setContent {
            LocketTheme {
                CompositionLocalProvider(LocalAnimationsEnabled provides false) {
                    Column {
                        GroupedListRowCard(GroupedRowPosition.SINGLE) { LocketListRow("تکی") }
                        GroupedListRowCard(GroupedRowPosition.FIRST) { LocketListRow("اول") }
                        GroupedListRowCard(GroupedRowPosition.MIDDLE) { LocketListRow("میانی") }
                        GroupedListRowCard(GroupedRowPosition.LAST) { LocketListRow("آخر") }
                    }
                }
            }
        }
        composeRule.onNodeWithText("تکی").assertIsDisplayed()
        composeRule.onNodeWithText("اول").assertIsDisplayed()
        composeRule.onNodeWithText("میانی").assertIsDisplayed()
        composeRule.onNodeWithText("آخر").assertIsDisplayed()
    }
}
