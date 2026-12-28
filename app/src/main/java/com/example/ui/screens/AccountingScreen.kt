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
import com.example.ui.components.PrivacyAmountText
import com.example.ui.components.SectionStatusView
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

        AnimatedContent(
            targetState = subTab,
            transitionSpec = {
                val forward = targetState > initialState
                (fadeIn(LocketMotion.smoothTween(200)) +
                    slideInHorizontally(LocketMotion.slideOffsetSpring()) { if (forward) -it / 6 else it / 6 } +
                    scaleIn(initialScale = 0.98f, animationSpec = LocketMotion.fluidSpring()))
                    .togetherWith(
                        fadeOut(LocketMotion.smoothTween(140)) +
                            slideOutHorizontally(LocketMotion.slideOffsetSpring()) { if (forward) it / 6 else -it / 6 }
                    )
            },
            label = "accounting_subtab",
            modifier = Modifier.weight(1f)
        ) { tab ->
            when (tab) {
                0 -> TransactionsTab(vm, transactions, accounts, categories, settings.hideAmounts) { selectedTxId = it.id }
                1 -> AccountsTab(accounts, settings.hideAmounts) { editingAccount = it }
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
private fun TransactionsTab(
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
        verticalArrangement = Arrangement.spacedBy(10.dp)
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
                            .padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 2.dp),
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
                item(key = "group_$dayKey") {
                    GroupedListCard(modifier = Modifier.animateItem()) {
                        dayTxs.forEachIndexed { idx, tx ->
                            val bank = IranianBanks.byId(tx.bankId)
                            val catName = catMap[tx.categoryId]?.nameFa
                            val sub = buildString {
                                append(catName ?: if (tx.isInternalTransfer) "انتقال داخلی" else "بدون دسته‌بندی")
                                if (tx.reason.isNotBlank()) append(" • ${tx.reason}")
                                if (tx.linkedDebtId != null) append(" • متصل به دفترچه")
                            }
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
                            if (idx < dayTxs.lastIndex) LocketListDivider()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountsTab(
    accounts: List<BankAccountEntity>,
    hideAmounts: Boolean,
    onEdit: (BankAccountEntity) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (accounts.isEmpty()) {
            item {
                GlassCard {
                    SectionStatusView(
                        icon = Icons.Rounded.AccountBalance,
                        title = "حساب بانکی ثبت نشده است",
                        description = "پس از تأیید فرستنده بانکی، حساب‌ها به‌صورت خودکار با آخرین مانده اعلامی بانک ساخته می‌شوند."
                    )
                }
            }
        } else {
            items(accounts, key = { it.id }) { acc ->
                val bank = IranianBanks.byId(acc.bankId)
                GlassCard(
                    accentTint = bank.color,
                    onClick = { onEdit(acc) },
                    modifier = Modifier.animateItem()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        LocketIconTile(
                            icon = Icons.Rounded.AccountBalance,
                            tint = bank.color,
                            size = 46.dp,
                            iconSize = 22.dp,
                            cornerRadius = 15.dp
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    acc.displayName,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                LocketBadgePill(
                                    text = if (acc.hidden) "مخفی" else if (acc.includeInTotal) "در کل" else "جدا",
                                    tint = if (acc.hidden) MaterialTheme.colorScheme.onSurfaceVariant else bank.color
                                )
                            }
                            Text(
                                bank.nameFa,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom
                    ) {
                        LtrText(
                            PersianFormat.formatMaskedCardTail(acc.maskedTail),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = VazirmatnFamily,
                                fontFeatureSettings = "tnum",
                                letterSpacing = 0.6.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        PrivacyAmountText(
                            rial = acc.latestBalanceRial,
                            hideAmounts = hideAmounts,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SendersAndReviewTab(
    vm: LocketViewModel,
    senders: List<BankSenderEntity>,
    reviewQueue: List<ReviewQueueEntity>,
    discrepancies: List<DiscrepancyEntity>,
    hideAmounts: Boolean
) {
    val glass = LocalLocketGlass.current
    val pending = senders.filter { it.status == "PENDING" }
    val approved = senders.filter { it.status == "APPROVED" }
    val rejected = senders.filter { it.status == "REJECTED" }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (discrepancies.isNotEmpty()) {
            item { LocketSectionHeader("اختلاف موجودی نیاز به تأیید", count = discrepancies.size, accentColor = glass.warningColor) }
            items(discrepancies, key = { it.id }) { d ->
                GlassCard(accentTint = glass.warningColor, modifier = Modifier.animateItem()) {
                    Text("اختلاف تراز بیش از ۵٬۰۰۰ تومان", fontWeight = FontWeight.Bold)
                    Text("انتظار زنجیره: ${Money.formatTomanFromRial(d.expectedBalanceRial, hideAmounts)}", style = MaterialTheme.typography.bodySmall)
                    Text("موجودی اعلامی بانک: ${Money.formatTomanFromRial(d.bankStatedBalanceRial, hideAmounts)}", style = MaterialTheme.typography.bodySmall)
                    Text("مقدار تعدیل: ${Money.formatTomanFromRial(d.differenceRial, hideAmounts, showSign = true)}", style = MaterialTheme.typography.bodySmall, color = glass.warningColor)
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { vm.confirmAdjustment(d) }, shape = RoundedCornerShape(14.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("تأیید ثبت تعدیل خنثی")
                    }
                }
            }
        }

        if (pending.isNotEmpty()) {
            item { LocketSectionHeader("فرستنده‌های منتظر تأیید", count = pending.size) }
            items(pending, key = { it.id }) { s ->
                val bank = IranianBanks.byId(s.bankId)
                GlassCard(accentTint = MaterialTheme.colorScheme.primary, modifier = Modifier.animateItem()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        LocketMonogramTile(letter = bank.shortNameFa, tint = bank.color)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(bank.nameFa, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text("فرستنده: ${s.senderAddress} • ${PersianFormat.formatInt(s.messageCount)} پیامک", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        LocketBadgePill("جدید", MaterialTheme.colorScheme.primary)
                    }
                    Spacer(Modifier.height(6.dp))
                    s.lastBalanceRial?.let { Text("آخرین مانده: ${Money.formatTomanFromRial(it, hideAmounts)}", style = MaterialTheme.typography.bodySmall) }
                    s.lastAmountRial?.let { Text("آخرین تراکنش: ${Money.formatTomanFromRial(it, hideAmounts)} (${if (s.lastDirection == "IN") "واریز" else "برداشت"})", style = MaterialTheme.typography.bodySmall) }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("کارت/حساب:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        LtrText(
                            PersianFormat.formatMaskedCardTail(s.maskedTail),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = VazirmatnFamily, fontFeatureSettings = "tnum", letterSpacing = 0.4.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.approveSender(s) }, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("تأیید") }
                        OutlinedButton(onClick = { vm.rejectSender(s) }, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("رد") }
                    }
                }
            }
        }

        if (reviewQueue.isNotEmpty()) {
            item { LocketSectionHeader("صف بررسی پیامک‌های مبهم", count = reviewQueue.size, accentColor = glass.warningColor) }
            items(reviewQueue, key = { it.id }) { item ->
                var showResolve by remember { mutableStateOf(false) }
                GlassCard(accentTint = glass.warningColor, modifier = Modifier.animateItem()) {
                    Text("فرستنده: ${item.senderAddress}", fontWeight = FontWeight.Bold)
                    Text(item.reasonFa, style = MaterialTheme.typography.bodySmall, color = glass.warningColor)
                    item.extractedAmountRial?.let { Text("مبلغ احتمالی: ${Money.formatTomanFromRial(it, hideAmounts)}", style = MaterialTheme.typography.bodySmall) }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { showResolve = true },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        ) { Text("تأیید / اصلاح") }
                        OutlinedButton(
                            onClick = { vm.resolveReviewItem(item, approveAsTransaction = false) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        ) { Text("نادیده گرفتن") }
                    }
                }
                if (showResolve) {
                    var dir by remember { mutableStateOf("OUT") }
                    var amountTomanStr by remember {
                        mutableStateOf(item.extractedAmountRial?.let { (it / 10L).toString() }.orEmpty())
                    }
                    var merchant by remember { mutableStateOf("") }
                    var err by remember { mutableStateOf<String?>(null) }
                    AlertDialog(
                        onDismissRequest = { showResolve = false },
                        shape = LocketDialogShape,
                        title = { Text("تأیید و اصلاح پیامک مبهم", fontWeight = FontWeight.Bold) },
                        text = {
                            Column(
                                modifier = Modifier.verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("فرستنده: ${item.senderAddress}", style = MaterialTheme.typography.bodySmall)
                                LiquidSegmentedControl(
                                    options = listOf("برداشت", "واریز"),
                                    selectedIndex = if (dir == "IN") 1 else 0,
                                    onSelect = { dir = if (it == 1) "IN" else "OUT" }
                                )
                                OutlinedTextField(
                                    value = amountTomanStr,
                                    onValueChange = { amountTomanStr = PersianFormat.toLatinDigits(it).filter(Char::isDigit); err = null },
                                    label = { Text("مبلغ (تومان)") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = merchant,
                                    onValueChange = { merchant = it },
                                    label = { Text("پذیرنده / شرح (اختیاری)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                err?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                            }
                        },
                        confirmButton = {
                            Button(onClick = {
                                val amt = amountTomanStr.toLongOrNull()
                                if (amt == null || amt <= 0L) {
                                    err = "لطفاً مبلغ معتبر (بیش از صفر) وارد کنید."
                                } else {
                                    vm.resolveReviewItem(item, approveAsTransaction = true, direction = dir, amountToman = amt, merchant = merchant)
                                    showResolve = false
                                }
                            }) { Text("ثبت تراکنش") }
                        },
                        dismissButton = { TextButton(onClick = { showResolve = false }) { Text("انصراف") } }
                    )
                }
            }
        }

        if (approved.isNotEmpty()) {
            item { LocketSectionHeader("فرستنده‌های تأییدشده", count = approved.size, accentColor = glass.depositColor) }
            item {
                GroupedListCard {
                    approved.forEachIndexed { idx, s ->
                        val bank = IranianBanks.byId(s.bankId)
                        LocketListRow(
                            title = bank.nameFa,
                            subtitle = s.senderAddress,
                            badgeText = if (s.autoApproved) "خودکار" else "دستی",
                            badgeTint = glass.depositColor,
                            leading = { LocketMonogramTile(letter = bank.shortNameFa, tint = bank.color, size = 38.dp, cornerRadius = 12.dp) },
                            trailing = {
                                TextButton(onClick = { vm.revokeSender(s) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Text("لغو", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        )
                        if (idx < approved.lastIndex) LocketListDivider(insetStart = 64.dp)
                    }
                }
            }
        }

        if (rejected.isNotEmpty()) {
            item { LocketSectionHeader("فرستنده‌های ردشده", count = rejected.size, accentColor = MaterialTheme.colorScheme.error) }
            item {
                GroupedListCard {
                    rejected.forEachIndexed { idx, s ->
                        val bank = IranianBanks.byId(s.bankId)
                        LocketListRow(
                            title = bank.nameFa,
                            subtitle = s.senderAddress,
                            leading = { LocketMonogramTile(letter = bank.shortNameFa, tint = MaterialTheme.colorScheme.onSurfaceVariant, size = 38.dp, cornerRadius = 12.dp) },
                            trailing = {
                                TextButton(onClick = { vm.approveSender(s) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Text("تأیید مجدد")
                                }
                            }
                        )
                        if (idx < rejected.lastIndex) LocketListDivider(insetStart = 64.dp)
                    }
                }
            }
        }

        if (senders.isEmpty() && reviewQueue.isEmpty() && discrepancies.isEmpty()) {
            item {
                GlassCard {
                    SectionStatusView(
                        icon = Icons.Rounded.VerifiedUser,
                        title = "موردی برای بررسی نیست",
                        description = "فرستنده‌های بانکی شناسایی‌شده اینجا برای تأیید یا رد نمایش داده می‌شوند."
                    )
                }
            }
        }
    }
}

@Composable
private fun MonthlyReportTab(
    vm: LocketViewModel,
    transactions: List<BankTransactionEntity>,
    accounts: List<BankAccountEntity>,
    categories: List<CategoryEntity>,
    hideAmounts: Boolean
) {
    val glass = LocalLocketGlass.current
    val today = remember { JalaliCalendar.today() }
    var viewYear by remember { mutableIntStateOf(today.year) }
    var viewMonth by remember { mutableIntStateOf(today.month) }
    val report = remember(viewYear, viewMonth, transactions, categories) {
        vm.computeMonthlyReport(viewYear, viewMonth, transactions, categories)
    }

    // H-12: shared per-day total-of-latest-balances series (same as Home).
    val balanceSeries = remember(viewYear, viewMonth, transactions, accounts) {
        val (mStart, mEnd) = JalaliCalendar.monthBoundsMillis(viewYear, viewMonth)
        com.example.modules.accounting.BalanceSeries
            .perDayTotalLatestBalances(transactions, accounts, mStart, mEnd)
            .map { (day, total) -> day.day to total }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            GlassCard(elevated = true, accentTint = MaterialTheme.colorScheme.primary) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        val p = JalaliCalendar.addMonths(JalaliDate(viewYear, viewMonth, 1), -1)
                        viewYear = p.year; viewMonth = p.month
                    }) { Icon(Icons.Rounded.KeyboardArrowRight, "ماه قبل") } // H-11: non-mirrored, RTL prev points right
                    AnimatedContent(
                        targetState = "${JalaliCalendar.monthName(viewMonth)} ${PersianFormat.toPersianDigits(viewYear.toString())}",
                        transitionSpec = { fadeIn(LocketMotion.smoothTween(180)) togetherWith fadeOut(LocketMotion.smoothTween(120)) },
                        label = "report_month"
                    ) { label ->
                        Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    IconButton(onClick = {
                        val n = JalaliCalendar.addMonths(JalaliDate(viewYear, viewMonth, 1), 1)
                        viewYear = n.year; viewMonth = n.month
                    }) { Icon(Icons.Rounded.KeyboardArrowLeft, "ماه بعد") } // H-11: non-mirrored, RTL next points left
                }
                Spacer(Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GlassCard(padding = 12.dp, accentTint = glass.depositColor, modifier = Modifier.weight(1f)) {
                        Text("درآمد ماه", style = MaterialTheme.typography.labelSmall, color = glass.depositColor)
                        PrivacyAmountText(rial = report.incomeRial, hideAmounts = hideAmounts, color = glass.depositColor, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                    }
                    GlassCard(padding = 12.dp, accentTint = glass.withdrawColor, modifier = Modifier.weight(1f)) {
                        Text("هزینه ماه", style = MaterialTheme.typography.labelSmall, color = glass.withdrawColor)
                        PrivacyAmountText(rial = report.expenseRial, hideAmounts = hideAmounts, color = glass.withdrawColor, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                    }
                }
                Spacer(Modifier.height(10.dp))
                LocketRatioBar(
                    primaryValue = report.incomeRial,
                    secondaryValue = report.expenseRial,
                    primaryColor = glass.depositColor,
                    secondaryColor = glass.withdrawColor,
                    trackColor = glass.glassBorderSubtle
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = glass.glassBorderSubtle)
                ReportRow("مانده خالص", report.netRial, hideAmounts, MaterialTheme.colorScheme.primary)
                ReportRow("تغییر نسبت به ماه قبل", report.netRial - report.prevMonthNetRial, hideAmounts, MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (balanceSeries.size >= 2) {
            item {
                GlassCard {
                    Text("روند تراز روزانه کل حساب‌ها", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "جمع آخرین موجودی اعلامی هر حساب در پایان هر روز",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    val lineColor = MaterialTheme.colorScheme.primary
                    val minV = balanceSeries.minOf { it.second }
                    val maxV = balanceSeries.maxOf { it.second }
                    val span = (maxV - minV).coerceAtLeast(1L).toFloat()
                    Canvas(modifier = Modifier.fillMaxWidth().height(110.dp)) {
                        val path = Path()
                        balanceSeries.forEachIndexed { idx, (_, value) ->
                            val x = if (balanceSeries.size == 1) size.width / 2f else (idx.toFloat() / (balanceSeries.size - 1)) * size.width
                            val norm = (value - minV).toFloat() / span
                            val y = size.height - 10.dp.toPx() - norm * (size.height - 20.dp.toPx())
                            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(
                            path = path,
                            color = lineColor,
                            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )
                        val lastIdx = balanceSeries.lastIndex
                        val lx = size.width
                        val ly = size.height - 10.dp.toPx() - ((balanceSeries.last().second - minV).toFloat() / span) * (size.height - 20.dp.toPx())
                        drawCircle(color = lineColor, radius = 4.5.dp.toPx(), center = Offset(lx, ly))
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("روز ${PersianFormat.formatInt(balanceSeries.first().first)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(Money.formatTomanFromRial(balanceSeries.last().second, hideAmounts), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = lineColor)
                        Text("روز ${PersianFormat.formatInt(balanceSeries.last().first)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        item {
            GlassCard {
                Text("اقلام جداگانه (خارج از درآمد/هزینه)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                ReportRow("کارمزد بانکی", report.feeRial, hideAmounts, MaterialTheme.colorScheme.onSurfaceVariant)
                ReportRow("انتقال‌های داخلی", report.internalTransferRial, hideAmounts, MaterialTheme.colorScheme.onSurfaceVariant)
                ReportRow("تعدیل تراز", report.adjustmentRial, hideAmounts, MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (report.categoryBreakdown.isNotEmpty()) {
            item {
                GlassCard {
                    Text("تفکیک هزینه بر اساس دسته‌بندی", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    val maxVal = report.categoryBreakdown.maxOf { it.second }.coerceAtLeast(1L)
                    report.categoryBreakdown.forEach { (name, rial) ->
                        val ratio by animateFloatAsState(
                            targetValue = (rial.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f),
                            animationSpec = LocketMotion.fluidSpring(),
                            label = "cat_bar_$name"
                        )
                        Column(modifier = Modifier.padding(vertical = 4.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 8.dp))
                                Text(Money.formatTomanFromRial(rial, hideAmounts), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                            Spacer(Modifier.height(4.dp))
                            LinearProgressIndicator(
                                progress = { ratio },
                                modifier = Modifier.fillMaxWidth().height(7.dp).clip(CircleShape)
                            )
                        }
                    }
                }
            }
        }
        if (report.topMerchants.isNotEmpty()) {
            item {
                GlassCard {
                    Text("پذیرندگان برتر", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    report.topMerchants.forEach { (merchant, rial) ->
                        ReportRow(merchant, rial, hideAmounts, MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
        item {
            GlassCard(padding = 12.dp) {
                Text(Money.ROUNDING_EXPLANATION_FA, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ReportRow(label: String, rial: Long, hideAmounts: Boolean, valueColor: androidx.compose.ui.graphics.Color) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 8.dp))
        PrivacyAmountText(rial = rial, hideAmounts = hideAmounts, color = valueColor, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold))
    }
}

@Composable
private fun SmsImportDialog(vm: LocketViewModel, prefillText: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val progress by vm.importProgress.collectAsStateWithLifecycle()
    // M-06: import draft survives rotation (saveable, non-secret text the
    // user pasted themselves; OTP codes are never stored by the parser).
    var sender by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var text by androidx.compose.runtime.saveable.rememberSaveable(prefillText) {
        mutableStateOf(prefillText)
    }
    // H-13: request SMS permission in context, with system-settings fallback.
    var smsGranted by remember {
        mutableStateOf(
            androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.READ_SMS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
                androidx.core.content.ContextCompat.checkSelfPermission(
                    context, android.Manifest.permission.RECEIVE_SMS
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        )
    }
    var smsRequested by remember { mutableStateOf(false) }
    val smsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        vm.clearExternalActivityExemption()
        smsRequested = true
        smsGranted = results[android.Manifest.permission.READ_SMS] == true &&
            results[android.Manifest.permission.RECEIVE_SMS] == true
    }

    // H-02: the SMS text file picker is a real ActivityResult launch, so it
    // gets the scoped exemption and clears it on result.
    val fileScope = rememberCoroutineScope()
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        vm.clearExternalActivityExemption()
        if (uri != null) {
            // L-04: read the picked file on IO with a hard size cap instead
            // of an unbounded readText() on the main thread.
            fileScope.launch {
                val result = runCatching {
                    withContext(kotlinx.coroutines.Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            com.example.core.util.PickedFileReader.readTextLimited(
                                input,
                                com.example.core.util.PickedFileReader.MAX_SMS_TEXT_BYTES
                            )
                        } ?: error("Cannot open input stream")
                    }
                }
                result.onSuccess { content -> text = content }
                    .onFailure { e ->
                        vm.emitToast(
                            if (e is com.example.core.util.PickedFileReader.FileTooLargeException) {
                                "فایل انتخاب‌شده بیش از حد بزرگ است."
                            } else {
                                "خواندن فایل انتخاب‌شده ناموفق بود."
                            }
                        )
                    }
            }
        }
    }

    LocketFullScreenEditor(
        onDismissRequest = onDismiss,
        title = { Text("ورود پیامک بانکی", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "پیامک‌های بانکی ۳ ماه اخیر را از صندوق ورودی بخوانید، یا متن / فایل متنی وارد کنید. پیامک‌های شخصی و تبلیغاتی و کدهای OTP هرگز ذخیره نمی‌شوند.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!smsGranted) {
                    Text(
                        if (smsRequested) {
                            "مجوز پیامک رد شده است؛ بدون آن فقط ورود دستی ممکن است. می‌توانید از تنظیمات سیستم مجوز را فعال کنید."
                        } else {
                            "برای دریافت خودکار پیامک‌های بانکی، مجوز پیامک لازم است."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (smsRequested) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = {
                            if (smsRequested) {
                                runCatching {
                                    context.startActivity(
                                        android.content.Intent(
                                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            android.net.Uri.parse("package:${context.packageName}")
                                        )
                                    )
                                }
                            } else {
                                vm.markExternalActivityLaunched(
                                    com.example.ui.ExternalActivityKind.PERMISSION_REQUEST
                                )
                                smsPermissionLauncher.launch(
                                    arrayOf(
                                        android.Manifest.permission.RECEIVE_SMS,
                                        android.Manifest.permission.READ_SMS
                                    )
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .testTag("sms_permission_request")
                    ) {
                        Text(if (smsRequested) "باز کردن تنظیمات سیستم" else "درخواست مجوز پیامک")
                    }
                }
                FilledTonalButton(
                    enabled = !progress.active,
                    onClick = { vm.importLastThreeMonthsSms() },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("accounting_import_3m")
                ) {
                    Icon(Icons.Rounded.Inbox, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("دریافت پیامک‌های ۳ ماه اخیر")
                }
                HorizontalDivider()
                OutlinedTextField(
                    value = sender,
                    onValueChange = { sender = it },
                    label = { Text("سرشماره یا نام فرستنده (اختیاری)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("متن پیامک‌ها") },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = {
                        vm.markExternalActivityLaunched(
                            com.example.ui.ExternalActivityKind.FILE_PICKER
                        )
                        filePicker.launch(arrayOf("text/*"))
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.FileOpen, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("انتخاب فایل متنی")
                }
                if (progress.active || progress.finished || progress.cancelled) {
                    LinearProgressIndicator(progress = { progress.percent / 100f }, modifier = Modifier.fillMaxWidth())
                    Text(
                        "جدید: ${PersianFormat.formatInt(progress.addedTransactions)} • بررسی: ${PersianFormat.formatInt(progress.queuedForReview)} • تکراری: ${PersianFormat.formatInt(progress.skippedDuplicates)}",
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        },
        confirmButton = {
            if (progress.active) {
                OutlinedButton(
                    onClick = { vm.cancelSmsImport() },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("لغو") }
            } else {
                Button(
                    enabled = text.isNotBlank(),
                    onClick = { vm.importSmsTextBlock(sender, text) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("پردازش پیامک") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("بستن") }
        }
    )
}

@Composable
private fun TransactionDetailDialog(
    tx: BankTransactionEntity,
    categories: List<CategoryEntity>,
    hideAmounts: Boolean,
    onDismiss: () -> Unit,
    onSave: (String?, String) -> Unit,
    onAcceptSuggestion: () -> Unit,
    onUnmarkInternal: () -> Unit
) {
    var reason by androidx.compose.runtime.saveable.rememberSaveable(tx.id) {
        mutableStateOf(tx.reason)
    }
    var selectedCat by androidx.compose.runtime.saveable.rememberSaveable(tx.id) {
        mutableStateOf(tx.categoryId)
    }
    val bank = IranianBanks.byId(tx.bankId)
    // C-03: tx.direction is IN/OUT/NEUTRAL while category.kind is
    // INCOME/EXPENSE/NEUTRAL — map through CategoryKind, never compare raw.
    val matchingCats = DefaultCategories.categoriesForDirection(categories, tx.direction)
    val suggestedName = categories.firstOrNull { it.id == tx.suggestedCategoryId }?.nameFa

    LocketFullScreenEditor(
        onDismissRequest = onDismiss,
        title = { Text(tx.merchantOrCounterparty.ifBlank { bank.nameFa }, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("مبلغ: ${Money.formatTomanFromRial(tx.amountRial, hideAmounts)}", fontWeight = FontWeight.Bold)
                Text("زمان: ${JalaliCalendar.formatDateTime(tx.occurredAt)}", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("کارت/حساب:", style = MaterialTheme.typography.labelSmall)
                    LtrText(
                        PersianFormat.formatMaskedCardTail(tx.maskedTail),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = VazirmatnFamily, fontFeatureSettings = "tnum", letterSpacing = 0.4.sp)
                    )
                }
                if (suggestedName != null && tx.categoryId == null) {
                    FilledTonalButton(onClick = onAcceptSuggestion, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text("تأیید پیشنهاد هوشمند: $suggestedName")
                    }
                }
                if (tx.isInternalTransfer) {
                    OutlinedButton(onClick = onUnmarkInternal, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text("این یک انتقال داخلی نیست")
                    }
                }
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = { Text("علت یا یادداشت تراکنش") },
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DefaultCategories.PREDEFINED_REASONS.take(6).forEach { chip ->
                        AssistChip(onClick = { reason = chip }, label = { Text(chip) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                Text("دسته‌بندی:", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    matchingCats.forEach { cat ->
                        FilterChip(
                            selected = selectedCat == cat.id,
                            onClick = { selectedCat = cat.id },
                            label = { Text(cat.nameFa) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }
        },
        confirmButton = { Button(onClick = { onSave(selectedCat, reason) }) { Text("ذخیره") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("بستن") } }
    )
}

@Composable
private fun EditBankAccountDialog(
    account: BankAccountEntity,
    onDismiss: () -> Unit,
    onSave: (BankAccountEntity) -> Unit
) {
    var name by remember { mutableStateOf(account.displayName) }
    var includeInTotal by remember { mutableStateOf(account.includeInTotal) }
    var hidden by remember { mutableStateOf(account.hidden) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = LocketDialogShape,
        title = { Text("ویرایش حساب بانکی", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("نام حساب") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("محاسبه در موجودی کل", modifier = Modifier.weight(1f).padding(end = 8.dp))
                    Switch(checked = includeInTotal, onCheckedChange = { includeInTotal = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("مخفی کردن حساب", modifier = Modifier.weight(1f).padding(end = 8.dp))
                    Switch(checked = hidden, onCheckedChange = { hidden = it })
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(account.copy(displayName = name.trim().ifBlank { account.displayName }, includeInTotal = includeInTotal, hidden = hidden)) }) {
                Text("ذخیره")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("انصراف") } }
    )
}
