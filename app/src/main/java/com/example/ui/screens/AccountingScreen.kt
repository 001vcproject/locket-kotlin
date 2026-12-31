package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.expandVertically
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.data.BankAccountEntity
import com.example.core.util.PersianFormat
import com.example.ui.LocketDeepLink
import com.example.ui.LocketViewModel
import com.example.ui.components.LiquidSegmentedControl
import com.example.ui.components.LocketHeaderBar
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocketMotion

/**
 * Coherent Accounting hub with exactly two separate sections:
 *  - «حساب‌های بانکی»: single swipe-only card deck directly over all transactions
 *    (tapping a card opens its dedicated account view).
 *  - «سایر دارایی‌ها»: gold, coins, currency, and custom holdings valued via TGJU.
 *
 * Sender Review (with badge count), Monthly Report, and SMS Import stay naturally
 * reachable from header actions instead of four separate top tabs.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun AccountingScreen(vm: LocketViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val accounts by vm.bankAccounts.collectAsStateWithLifecycle()
    val senders by vm.senders.collectAsStateWithLifecycle()
    val transactions by vm.transactions.collectAsStateWithLifecycle()
    val categories by vm.categories.collectAsStateWithLifecycle()
    val reviewQueue by vm.reviewQueue.collectAsStateWithLifecycle()
    val discrepancies by vm.discrepancies.collectAsStateWithLifecycle()
    val incomingShared by vm.incomingSharedSms.collectAsStateWithLifecycle()
    val otherAssets by vm.otherAssets.collectAsStateWithLifecycle()
    val marketRates by vm.marketRates.collectAsStateWithLifecycle()
    val ratesStatus by vm.marketRatesStatus.collectAsStateWithLifecycle()

    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val section = uiState.accountingSubTab.coerceIn(0, 1)
    val focusedAccount = accounts.firstOrNull { it.id == uiState.focusedBankAccountId }

    // Keeps scroll position and the unfolded wallet when coming back from an account.
    val contentStates = rememberSaveableStateHolder()

    var showImportSheet by rememberSaveable { mutableStateOf(false) }
    var showReviewSheet by rememberSaveable { mutableStateOf(false) }
    var showReportSheet by rememberSaveable { mutableStateOf(false) }
    var selectedTxId by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedTx = transactions.firstOrNull { it.id == selectedTxId }
    var editingAccount by remember { mutableStateOf<BankAccountEntity?>(null) }

    val reviewBadge = senders.count { it.status == "PENDING" } + discrepancies.size + reviewQueue.size

    LaunchedEffect(incomingShared) {
        if (!incomingShared.isNullOrBlank()) showImportSheet = true
    }

    val pendingLink by vm.pendingDeepLink.collectAsStateWithLifecycle()
    LaunchedEffect(pendingLink, transactions) {
        when (val link = pendingLink) {
            is LocketDeepLink.AccountingTransactions,
            is LocketDeepLink.AccountingAccounts -> {
                showReviewSheet = false
                showReportSheet = false
                vm.updateUiState { it.copy(accountingSubTab = 0, focusedBankAccountId = null) }
            }
            is LocketDeepLink.AccountingImport -> {
                showReviewSheet = false
                showReportSheet = false
                vm.updateUiState { it.copy(accountingSubTab = 0) }
                showImportSheet = true
            }
            is LocketDeepLink.AccountingTransaction -> {
                showReviewSheet = false
                showReportSheet = false
                vm.updateUiState { it.copy(accountingSubTab = 0) }
                selectedTxId = link.transactionId
            }
            is LocketDeepLink.AccountingReview -> {
                showReportSheet = false
                vm.updateUiState { it.copy(accountingSubTab = 0) }
                showReviewSheet = true
            }
            is LocketDeepLink.AccountingReport -> {
                showReviewSheet = false
                vm.updateUiState { it.copy(accountingSubTab = 0) }
                showReportSheet = true
            }
            is LocketDeepLink.AccountingOtherAssets -> {
                showReviewSheet = false
                showReportSheet = false
                vm.updateUiState { it.copy(accountingSubTab = 1, focusedBankAccountId = null) }
            }
            else -> Unit
        }
        if (pendingLink?.tab == "accounting") {
            pendingLink?.let { vm.consumeDeepLink(it) }
        }
    }

    val animationsEnabled = LocalAnimationsEnabled.current
    val activeViewKey = when {
        showReviewSheet -> "review"
        showReportSheet -> "report"
        else -> "main"
    }

    // Secondary full-screen sheets for Review and Monthly Report transition with smooth push/pop motion
    AnimatedContent(
        targetState = activeViewKey,
        transitionSpec = {
            if (!animationsEnabled) {
                fadeIn(snap()) togetherWith fadeOut(snap())
            } else {
                val enteringSheet = targetState != "main" && initialState == "main"
                val leavingSheet = targetState == "main" && initialState != "main"
                when {
                    enteringSheet -> (fadeIn(LocketMotion.smoothTween(220, true)) +
                        slideInVertically(LocketMotion.fluidSpring(true)) { it / 14 } +
                        scaleIn(initialScale = 0.98f, animationSpec = LocketMotion.fluidSpring(true))) togetherWith
                        (fadeOut(LocketMotion.exitTween(140, true)) +
                            scaleOut(targetScale = 0.97f, animationSpec = LocketMotion.exitTween(140, true)))
                    leavingSheet -> (fadeIn(LocketMotion.smoothTween(190, true)) +
                        scaleIn(initialScale = 0.97f, animationSpec = LocketMotion.fluidSpring(true))) togetherWith
                        (fadeOut(LocketMotion.exitTween(140, true)) +
                            slideOutVertically(LocketMotion.exitTween(150, true)) { it / 16 })
                    else -> fadeIn(LocketMotion.smoothTween(180, true)) togetherWith
                        fadeOut(LocketMotion.exitTween(120, true))
                }
            }
        },
        label = "accounting_subsheet_transition"
    ) { viewKey ->
        when (viewKey) {
            "review" -> {
                AccountingSubSheetScaffold(
                    title = "بررسی و تأیید فرستنده‌ها",
                    onBack = { showReviewSheet = false }
                ) {
                    SendersAndReviewTab(vm, senders, reviewQueue, discrepancies, settings.hideAmounts)
                }
            }
            "report" -> {
                AccountingSubSheetScaffold(
                    title = "گزارش ماهانه",
                    onBack = { showReportSheet = false }
                ) {
                    MonthlyReportTab(
                        vm = vm,
                        transactions = transactions,
                        accounts = accounts,
                        categories = categories,
                        hideAmounts = settings.hideAmounts,
                        onDrillIntoCategory = { catName ->
                            showReportSheet = false
                            vm.updateUiState { it.copy(accountingQuery = catName, accountingDirFilter = "OUT") }
                        }
                    )
                }
            }
            else -> {
                SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
                    val sharedScope = this
                    Column(modifier = Modifier.fillMaxSize()) {
                        // The account view has its own top bar; fold the hub chrome away.
                        AnimatedVisibility(
                            visible = section != 0 || focusedAccount == null,
                            enter = if (animationsEnabled) {
                                expandVertically(LocketMotion.fluidSpring(true), expandFrom = Alignment.Top) + fadeIn(LocketMotion.smoothTween(200, true))
                            } else fadeIn(snap()),
                            exit = if (animationsEnabled) {
                                shrinkVertically(LocketMotion.fluidSpring(true), shrinkTowards = Alignment.Top) + fadeOut(LocketMotion.exitTween(100, true))
                            } else fadeOut(snap())
                        ) {
                            Column {
                                LocketHeaderBar(
                                    title = "حسابداری",
                                    subtitle = if (section == 0) {
                                        if (transactions.isNotEmpty()) "${PersianFormat.formatInt(transactions.size)} تراکنش بانکی"
                                        else "بر اساس پیامک‌های بانکی تأییدشده"
                                    } else {
                                        if (otherAssets.isNotEmpty()) "${PersianFormat.formatInt(otherAssets.size)} دارایی غیربانکی"
                                        else "طلا، سکه، ارز و دارایی‌های خارج از بانک"
                                    },
                                    trailingContent = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            IconButton(
                                                onClick = { showReviewSheet = true },
                                                modifier = Modifier.testTag("open_accounting_review")
                                            ) {
                                                BadgedBox(badge = {
                                                    androidx.compose.animation.AnimatedVisibility(
                                                        visible = reviewBadge > 0,
                                                        enter = fadeIn(LocketMotion.smoothTween(140, animationsEnabled)) +
                                                            scaleIn(initialScale = 0.5f, animationSpec = LocketMotion.snappySpring(animationsEnabled)),
                                                        exit = fadeOut(LocketMotion.exitTween(100, animationsEnabled)) +
                                                            scaleOut(targetScale = 0.5f, animationSpec = LocketMotion.exitTween(100, animationsEnabled))
                                                    ) {
                                                        Badge { Text(PersianFormat.formatInt(reviewBadge)) }
                                                    }
                                                }) {
                                                    Icon(Icons.Rounded.VerifiedUser, contentDescription = "بررسی فرستنده‌ها")
                                                }
                                            }
                                        IconButton(
                                            onClick = { showReportSheet = true },
                                            modifier = Modifier.testTag("open_accounting_report")
                                        ) {
                                            Icon(Icons.Rounded.Assessment, contentDescription = "گزارش ماهانه")
                                        }
                                        FilledTonalButton(
                                            onClick = { showImportSheet = true },
                                            shape = RoundedCornerShape(14.dp),
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("open_sms_import")
                                        ) {
                                            Icon(Icons.Rounded.AddComment, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("پیامک")
                                        }
                                    }
                                }
                            )

                            // Exactly two clearly separate sections: Bank accounts | Other assets
                            LiquidSegmentedControl(
                                options = listOf("حساب‌های بانکی", "سایر دارایی‌ها"),
                                selectedIndex = section,
                                onSelect = { idx ->
                                    vm.updateUiState {
                                        it.copy(
                                            accountingSubTab = idx,
                                            focusedBankAccountId = if (idx == 0) it.focusedBankAccountId else null
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .padding(horizontal = 16.dp)
                                    .testTag("accounting_section_switcher")
                            )
                            Spacer(Modifier.height(10.dp))
                            }
                        }

                        AnimatedContent(
                            targetState = section to (focusedAccount?.id),
                            transitionSpec = {
                                if (!animationsEnabled) {
                                    fadeIn(snap()) togetherWith fadeOut(snap())
                                } else if (targetState.first == initialState.first) {
                                    // Only the tapped card travels (shared element); the rest cross-fades.
                                    (fadeIn(tween(durationMillis = 220, delayMillis = 80)) togetherWith
                                        fadeOut(tween(durationMillis = 110)))
                                        .using(SizeTransform(clip = false))
                                } else {
                                    val forward = targetState.first > initialState.first
                                    (fadeIn(LocketMotion.smoothTween(200, true)) +
                                        slideInHorizontally(LocketMotion.slideOffsetSpring(true)) { if (forward) -it / 6 else it / 6 }) togetherWith
                                        (fadeOut(LocketMotion.exitTween(140, true)) +
                                            slideOutHorizontally(LocketMotion.slideOffsetSpring(true)) { if (forward) it / 6 else -it / 6 })
                                }
                            },
                            label = "accounting_section",
                            modifier = Modifier.weight(1f)
                        ) { (activeSection, detailId) ->
                            val visibilityScope = this
                            CompositionLocalProvider(
                                LocalCardSharedScope provides sharedScope,
                                LocalCardVisibilityScope provides visibilityScope
                            ) {
                                contentStates.SaveableStateProvider("$activeSection/${detailId.orEmpty()}") {
                                    when (activeSection) {
                                        0 -> {
                                            val detail = accounts.firstOrNull { it.id == detailId }
                                            if (detail != null) {
                                                BankAccountDetailView(
                                                    account = detail,
                                                    allAccounts = accounts,
                                                    transactions = transactions,
                                                    categories = categories,
                                                    hideAmounts = settings.hideAmounts,
                                                    onBack = { vm.updateUiState { it.copy(focusedBankAccountId = null) } },
                                                    onEdit = { editingAccount = it },
                                                    onCopy = vm::copySecret,
                                                    onSelectTransaction = { selectedTxId = it.id }
                                                )
                                            } else {
                                                BankAccountsOverviewSection(
                                                    accounts = accounts,
                                                    transactions = transactions,
                                                    categories = categories,
                                                    hideAmounts = settings.hideAmounts,
                                                    query = uiState.accountingQuery,
                                                    dirFilter = uiState.accountingDirFilter,
                                                    selectedAccountId = uiState.selectedAccountId,
                                                    onQueryChange = { q -> vm.updateUiState { it.copy(accountingQuery = q) } },
                                                    onDirFilterChange = { d -> vm.updateUiState { it.copy(accountingDirFilter = d) } },
                                                    onSelectAccountInDeck = { id -> vm.updateUiState { it.copy(selectedAccountId = id) } },
                                                    onOpenAccountDetail = { acc -> vm.updateUiState { it.copy(focusedBankAccountId = acc.id, selectedAccountId = acc.id) } },
                                                    onSelectTransaction = { selectedTxId = it.id },
                                                    onEditAccount = { editingAccount = it },
                                                    onOpenReview = { showReviewSheet = true },
                                                    onOpenImport = { showImportSheet = true }
                                                )
                                            }
                                        }
                                        else -> OtherAssetsSection(
                                            assets = otherAssets,
                                            rates = marketRates,
                                            status = ratesStatus,
                                            hideAmounts = settings.hideAmounts,
                                            onRefreshRates = { vm.refreshMarketRates(force = true) },
                                            onSaveAsset = { key, name, unit, qty, manualRial, note, existing, onDone ->
                                                vm.saveOtherAsset(key, name, unit, qty, manualRial, note, existing, onDone)
                                            },
                                            onDeleteAsset = { vm.deleteOtherAsset(it) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showImportSheet) {
        SmsImportDialog(
            vm = vm,
            prefillText = incomingShared.orEmpty(),
            onDismiss = {
                vm.clearIncomingSharedSms()
                showImportSheet = false
            }
        )
    }

    selectedTx?.let { tx ->
        TransactionDetailDialog(
            tx = tx,
            categories = categories,
            hideAmounts = settings.hideAmounts,
            onDismiss = { selectedTxId = null },
            onSave = { catId, reason ->
                vm.updateTransaction(tx, catId, reason)
                selectedTxId = null
            },
            onAcceptSuggestion = {
                vm.acceptSuggestion(tx)
                selectedTxId = null
            },
            onUnmarkInternal = {
                vm.unmarkInternalTransfer(tx.id)
                selectedTxId = null
            }
        )
    }

    editingAccount?.let { acc ->
        EditBankAccountDialog(
            account = acc,
            onDismiss = { editingAccount = null },
            onSave = { updated ->
                vm.updateBankAccount(updated)
                editingAccount = null
            }
        )
    }
}

@Composable
private fun AccountingSubSheetScaffold(
    title: String,
    onBack: () -> Unit,
    content: @Composable () -> Unit
) {
    BackHandler(onBack = onBack)
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("accounting_subsheet_back")) {
                    // AutoMirrored ArrowBack points right in RTL (toward the start edge);
                    // ArrowForward mirrored to point left, i.e. into the screen.
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "بازگشت")
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
            }
            content()
        }
    }
}
