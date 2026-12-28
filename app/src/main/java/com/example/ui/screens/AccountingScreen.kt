package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.core.data.*
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.core.util.Money
import com.example.core.util.PersianFormat
import com.example.modules.accounting.DefaultCategories
import com.example.modules.accounting.IranianBanks
import com.example.ui.LocketViewModel
import com.example.ui.components.LocketFullScreenEditor
import com.example.ui.components.GlassCard
import com.example.ui.components.GlassSearchBar
import com.example.ui.components.GroupedListCard
import com.example.ui.components.LiquidSegmentedControl
import com.example.ui.components.LocketBadgePill
import com.example.ui.components.LocketDialogShape
import com.example.ui.components.LocketHeaderBar
import com.example.ui.components.LocketIconTile
import com.example.ui.components.LocketListDivider
import com.example.ui.components.LocketListRow
import com.example.ui.components.LtrText
import com.example.ui.components.LocketMonogramTile
import com.example.ui.components.LocketRatioBar
import com.example.ui.components.LocketSectionHeader
import com.example.ui.components.GroupedListRowCard
import com.example.ui.components.GroupedRowPosition
import com.example.ui.components.PrivacyAmountText
import com.example.ui.components.SectionStatusView
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketMotion
import com.example.ui.theme.VazirmatnFamily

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

    // M-06: sub-tab lives in the ViewModel — rotation/tab switch keep it.
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val subTab = uiState.accountingSubTab
    var showImportSheet by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf(false)
    }
    var selectedTxId by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf<String?>(null)
    }
    val selectedTx = transactions.firstOrNull { it.id == selectedTxId }
    var editingAccount by remember { mutableStateOf<BankAccountEntity?>(null) }

    LaunchedEffect(incomingShared) {
        if (!incomingShared.isNullOrBlank()) showImportSheet = true
    }

    // M-07: consume typed deep links (sub-tab + specific transaction).
    val pendingLink by vm.pendingDeepLink.collectAsStateWithLifecycle()
    LaunchedEffect(pendingLink, transactions) {
        when (val link = pendingLink) {
            is com.example.ui.LocketDeepLink.AccountingTransactions ->
                vm.updateUiState { it.copy(accountingSubTab = 0) }
            is com.example.ui.LocketDeepLink.AccountingImport -> {
                vm.updateUiState { it.copy(accountingSubTab = 0) }
                showImportSheet = true
            }
            is com.example.ui.LocketDeepLink.AccountingTransaction -> {
                vm.updateUiState { it.copy(accountingSubTab = 0) }
                selectedTxId = link.transactionId
            }
            is com.example.ui.LocketDeepLink.AccountingAccounts ->
                vm.updateUiState { it.copy(accountingSubTab = 1) }
            is com.example.ui.LocketDeepLink.AccountingReview ->
                vm.updateUiState { it.copy(accountingSubTab = 2) }
            is com.example.ui.LocketDeepLink.AccountingReport ->
                vm.updateUiState { it.copy(accountingSubTab = 3) }
            else -> Unit
        }
        if (pendingLink?.tab == "accounting") {
            pendingLink?.let { vm.consumeDeepLink(it) }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Header
        LocketHeaderBar(
            title = "حسابداری",
            subtitle = if (transactions.isNotEmpty()) "${PersianFormat.formatInt(transactions.size)} تراکنش ثبت‌شده" else "بر اساس پیامک‌های بانکی تأییدشده",
            trailingContent = {
                FilledTonalButton(
                    onClick = { showImportSheet = true },
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("open_sms_import")
                ) {
                    Icon(Icons.Rounded.AddComment, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("ورود پیامک")
                }
            }
        )

        // Sub-tabs with sliding liquid thumb
        val badge2 = senders.count { it.status == "PENDING" } + discrepancies.size + reviewQueue.size
        LiquidSegmentedControl(
            options = listOf(
                "تراکنش‌ها",
                "حساب‌ها",
                if (badge2 > 0) "بررسی (${PersianFormat.formatInt(badge2)})" else "بررسی",
                "گزارش"
            ),
            selectedIndex = subTab,
            onSelect = { idx -> vm.updateUiState { it.copy(accountingSubTab = idx) } },
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        Spacer(Modifier.height(10.dp))

        val animationsEnabled = LocalAnimationsEnabled.current
        AnimatedContent(
            targetState = subTab,
            transitionSpec = {
                if (!animationsEnabled) {
                    fadeIn(androidx.compose.animation.core.snap()) togetherWith
                        fadeOut(androidx.compose.animation.core.snap())
                } else {
                    val forward = targetState > initialState
                    (fadeIn(LocketMotion.smoothTween(200, true)) +
                        slideInHorizontally(LocketMotion.slideOffsetSpring(true)) { if (forward) -it / 6 else it / 6 } +
                        scaleIn(initialScale = 0.98f, animationSpec = LocketMotion.fluidSpring(true)))
                        .togetherWith(
                            fadeOut(LocketMotion.exitTween(140, true)) +
                                slideOutHorizontally(LocketMotion.slideOffsetSpring(true)) { if (forward) it / 6 else -it / 6 }
                        )
                }
            },
            label = "accounting_subtab",
            modifier = Modifier.weight(1f)
        ) { tab ->
            when (tab) {
                0 -> TransactionsTab(vm, transactions, accounts, categories, settings.hideAmounts) { selectedTxId = it.id }
                1 -> AccountsTab(
                    accounts = accounts,
                    hideAmounts = settings.hideAmounts,
                    viewMode = uiState.accountsViewMode,
                    selectedAccountId = uiState.selectedAccountId,
                    onViewModeChange = { mode -> vm.updateUiState { it.copy(accountsViewMode = mode) } },
                    onSelectAccount = { id -> vm.updateUiState { it.copy(selectedAccountId = id) } },
                    onEdit = { editingAccount = it }
                )
                2 -> SendersAndReviewTab(vm, senders, reviewQueue, discrepancies, settings.hideAmounts)
                3 -> MonthlyReportTab(vm, transactions, accounts, categories, settings.hideAmounts)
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
internal fun TransactionsTab(
    vm: LocketViewModel,
    transactions: List<BankTransactionEntity>,
    accounts: List<BankAccountEntity>,
    categories: List<CategoryEntity>,
    hideAmounts: Boolean,
    onSelect: (BankTransactionEntity) -> Unit
) {
    val glass = LocalLocketGlass.current
    // M-06: search text and direction filter survive rotation/tab switch.
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val query = uiState.accountingQuery
    val dirFilter = uiState.accountingDirFilter
    val catMap = remember(categories) { categories.associateBy { it.id } }

    val filtered = remember(transactions, query, dirFilter) {
        val q = PersianFormat.searchKey(query)
        transactions.filter { tx ->
            (dirFilter == "ALL" || tx.direction == dirFilter) &&
                (q.isEmpty() || PersianFormat.searchKey("${tx.merchantOrCounterparty} ${tx.reason} ${IranianBanks.byId(tx.bankId).nameFa}").contains(q))
        }
    }
    val groupedByDay = remember(filtered) {
        filtered.groupBy { JalaliCalendar.fromEpochMillis(it.occurredAt).dayKey() }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {
        item {
            GlassSearchBar(
                query = query,
                onQueryChange = { q -> vm.updateUiState { it.copy(accountingQuery = q) } },
                placeholder = "جستجو در پذیرنده، علت یا بانک..."
            )
            Spacer(Modifier.height(10.dp))
            val dirOptions = listOf("ALL", "IN", "OUT")
            LiquidSegmentedControl(
                options = listOf("همه", "واریز", "برداشت"),
                selectedIndex = dirOptions.indexOf(dirFilter).coerceAtLeast(0),
                onSelect = { idx -> vm.updateUiState { it.copy(accountingDirFilter = dirOptions[idx]) } }
            )
        }
        if (filtered.isEmpty()) {
            item {
                Spacer(Modifier.height(10.dp))
                GlassCard {
                    SectionStatusView(
                        icon = Icons.AutoMirrored.Rounded.ReceiptLong,
                        title = "تراکنشی یافت نشد",
                        description = "حسابداری فقط از روی پیامک‌های بانکی تأییدشده کار می‌کند و هیچ تراکنش دستی ندارد."
                    )
                }
            }
        } else {
            groupedByDay.forEach { (dayKey, dayTxs) ->
                val dayLabel = JalaliCalendar.fromEpochMillis(dayTxs.first().occurredAt).formatLong()
                val dayNet = dayTxs.filter { !it.isInternalTransfer && !it.isAdjustment }.sumOf { if (it.direction == "OUT") -it.amountRial else it.amountRial }
                item(key = "header_$dayKey") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp, end = 4.dp, top = 16.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = dayLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        PrivacyAmountText(
                            rial = dayNet,
                            hideAmounts = hideAmounts,
                            showSign = true,
                            color = if (dayNet >= 0L) glass.depositColor else glass.withdrawColor,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
                itemsIndexed(dayTxs, key = { _, tx -> tx.id }) { idx, tx ->
                    val bank = IranianBanks.byId(tx.bankId)
                    val catName = catMap[tx.categoryId]?.nameFa
                    val sub = buildString {
                        append(catName ?: if (tx.isInternalTransfer) "انتقال داخلی" else "بدون دسته‌بندی")
                        if (tx.reason.isNotBlank()) append(" • ${tx.reason}")
                        if (tx.linkedDebtId != null) append(" • متصل به دفترچه")
                    }
                    GroupedListRowCard(
                        position = GroupedRowPosition.forIndex(idx, dayTxs.size),
                        modifier = Modifier.animateItem()
                    ) {
                        LocketListRow(
                            title = tx.merchantOrCounterparty.ifBlank { bank.nameFa },
                            subtitle = "$sub • ${JalaliCalendar.formatTime(tx.occurredAt)}",
                            badgeText = when {
                                tx.isInternalTransfer -> "داخلی"
                                tx.isAdjustment -> "تعدیل"
                                else -> null
                            },
                            badgeTint = MaterialTheme.colorScheme.onSurfaceVariant,
                            leading = { LocketMonogramTile(letter = bank.shortNameFa, tint = bank.color) },
                            trailing = {
                                PrivacyAmountText(
                                    rial = if (tx.direction == "OUT") -tx.amountRial else tx.amountRial,
                                    hideAmounts = hideAmounts,
                                    showSign = true,
                                    color = when {
                                        tx.isInternalTransfer || tx.isAdjustment -> MaterialTheme.colorScheme.onSurfaceVariant
                                        tx.direction == "IN" -> glass.depositColor
                                        else -> glass.withdrawColor
                                    },
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                )
                            },
                            onClick = { onSelect(tx) }
                        )
                    }
                }
            }
        }
    }
}
