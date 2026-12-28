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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.data.*
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.core.util.Money
import com.example.core.util.PersianFormat
import com.example.modules.accounting.DefaultCategories
import com.example.modules.accounting.IranianBanks
import com.example.ui.LocketViewModel
import com.example.ui.components.GlassCard
import com.example.ui.components.GlassSearchBar
import com.example.ui.components.LiquidSegmentedControl
import com.example.ui.components.PrivacyAmountText
import com.example.ui.components.SectionStatusView
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketMotion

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

    var subTab by remember { mutableIntStateOf(0) } // 0=txs, 1=accounts, 2=senders, 3=report
    var showImportSheet by remember { mutableStateOf(false) }
    var selectedTx by remember { mutableStateOf<BankTransactionEntity?>(null) }
    var editingAccount by remember { mutableStateOf<BankAccountEntity?>(null) }

    LaunchedEffect(incomingShared) {
        if (!incomingShared.isNullOrBlank()) showImportSheet = true
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("حسابداری", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            FilledTonalButton(
                onClick = { showImportSheet = true },
                modifier = Modifier.heightIn(min = 48.dp).testTag("open_sms_import")
            ) {
                Icon(Icons.Rounded.AddComment, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("ورود پیامک")
            }
        }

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
            onSelect = { subTab = it },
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
                0 -> TransactionsTab(vm, transactions, accounts, categories, settings.hideAmounts) { selectedTx = it }
                1 -> AccountsTab(accounts, settings.hideAmounts) { editingAccount = it }
                2 -> SendersAndReviewTab(vm, senders, reviewQueue, discrepancies, settings.hideAmounts)
                3 -> MonthlyReportTab(vm, transactions, categories, settings.hideAmounts)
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
            onDismiss = { selectedTx = null },
            onSave = { catId, reason ->
                vm.updateTransaction(tx, catId, reason)
                selectedTx = null
            },
            onAcceptSuggestion = {
                vm.acceptSuggestion(tx)
                selectedTx = null
            },
            onUnmarkInternal = {
                vm.unmarkInternalTransfer(tx.id)
                selectedTx = null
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
    var query by remember { mutableStateOf("") }
    var dirFilter by remember { mutableStateOf("ALL") } // ALL, IN, OUT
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
                onQueryChange = { query = it },
                placeholder = "جستجو در پذیرنده، علت یا بانک..."
            )
            Spacer(Modifier.height(10.dp))
            val dirOptions = listOf("ALL", "IN", "OUT")
            LiquidSegmentedControl(
                options = listOf("همه", "واریز", "برداشت"),
                selectedIndex = dirOptions.indexOf(dirFilter).coerceAtLeast(0),
                onSelect = { dirFilter = dirOptions[it] }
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
            groupedByDay.forEach { (_, dayTxs) ->
                val dayLabel = JalaliCalendar.fromEpochMillis(dayTxs.first().occurredAt).formatLong()
                item {
                    Text(
                        text = dayLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 6.dp, start = 4.dp)
                    )
                }
                items(dayTxs, key = { it.id }) { tx ->
                    val bank = IranianBanks.byId(tx.bankId)
                    val catName = catMap[tx.categoryId]?.nameFa
                    GlassCard(
                        padding = 12.dp,
                        onClick = { onSelect(tx) },
                        modifier = Modifier.animateItem()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(CircleShape)
                                    .background(bank.color.copy(alpha = 0.18f))
                                    .border(1.dp, bank.color.copy(alpha = 0.35f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(bank.shortNameFa.take(1), color = bank.color, fontWeight = FontWeight.Bold)
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    tx.merchantOrCounterparty.ifBlank { bank.nameFa },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val sub = buildString {
                                    append(catName ?: if (tx.isInternalTransfer) "انتقال داخلی" else "بدون دسته‌بندی")
                                    if (tx.reason.isNotBlank()) append(" • ${tx.reason}")
                                    if (tx.linkedDebtId != null) append(" • متصل به دفترچه")
                                }
                                Text(
                                    sub,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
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
                                Text(JalaliCalendar.formatTime(tx.occurredAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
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
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(RoundedCornerShape(15.dp))
                                .background(bank.color.copy(alpha = 0.22f))
                                .border(1.dp, bank.color.copy(alpha = 0.35f), RoundedCornerShape(15.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.AccountBalance, null, tint = bank.color)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                acc.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${bank.nameFa} • ${if (acc.hidden) "مخفی" else if (acc.includeInTotal) "محاسبه در کل" else "خارج از جمع کل"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(PersianFormat.formatMaskedCardTail(acc.maskedTail), fontFamily = JetBrainsMonoFamily, style = MaterialTheme.typography.labelSmall)
                        }
                        PrivacyAmountText(
                            rial = acc.latestBalanceRial,
                            hideAmounts = hideAmounts,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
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
            item { Text("اختلاف موجودی نیاز به تأیید", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = glass.warningColor) }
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
            item { Text("فرستنده‌های منتظر تأیید", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold) }
            items(pending, key = { it.id }) { s ->
                val bank = IranianBanks.byId(s.bankId)
                GlassCard(accentTint = MaterialTheme.colorScheme.primary, modifier = Modifier.animateItem()) {
                    Text(bank.nameFa, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("فرستنده: ${s.senderAddress} • ${PersianFormat.formatInt(s.messageCount)} پیامک", style = MaterialTheme.typography.bodySmall)
                    s.lastBalanceRial?.let { Text("آخرین مانده: ${Money.formatTomanFromRial(it, hideAmounts)}", style = MaterialTheme.typography.bodySmall) }
                    s.lastAmountRial?.let { Text("آخرین تراکنش: ${Money.formatTomanFromRial(it, hideAmounts)} (${if (s.lastDirection == "IN") "واریز" else "برداشت"})", style = MaterialTheme.typography.bodySmall) }
                    Text("کارت/حساب: ${PersianFormat.formatMaskedCardTail(s.maskedTail)}", fontFamily = JetBrainsMonoFamily, style = MaterialTheme.typography.labelSmall)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.approveSender(s) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("تأیید") }
                        OutlinedButton(onClick = { vm.rejectSender(s) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("رد") }
                    }
                }
            }
        }

        if (reviewQueue.isNotEmpty()) {
            item { Text("صف بررسی پیامک‌های مبهم", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold) }
            items(reviewQueue, key = { it.id }) { item ->
                GlassCard {
                    Text("فرستنده: ${item.senderAddress}", fontWeight = FontWeight.Bold)
                    Text(item.reasonFa, style = MaterialTheme.typography.bodySmall, color = glass.warningColor)
                    item.extractedAmountRial?.let { Text("مبلغ احتمالی: ${Money.formatTomanFromRial(it, hideAmounts)}", style = MaterialTheme.typography.bodySmall) }
                }
            }
        }

        if (approved.isNotEmpty()) {
            item { Text("فرستنده‌های تأییدشده", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold) }
            items(approved, key = { it.id }) { s ->
                GlassCard(padding = 12.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                            Text("${IranianBanks.byId(s.bankId).nameFa} (${s.senderAddress})", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (s.autoApproved) "تأیید خودکار (هم‌بانک)" else "تأیید دستی", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { vm.revokeSender(s) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("لغو تأیید") }
                    }
                }
            }
        }

        if (rejected.isNotEmpty()) {
            item { Text("فرستنده‌های ردشده", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold) }
            items(rejected, key = { it.id }) { s ->
                GlassCard(padding = 12.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("${IranianBanks.byId(s.bankId).nameFa} (${s.senderAddress})", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 6.dp))
                        TextButton(onClick = { vm.approveSender(s) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("تأیید مجدد") }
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
                    }) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "ماه قبل") }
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
                    }) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "ماه بعد") }
                }
                Spacer(Modifier.height(10.dp))
                ReportRow("درآمد ماه", report.incomeRial, hideAmounts, glass.depositColor)
                ReportRow("هزینه ماه", report.expenseRial, hideAmounts, glass.withdrawColor)
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = glass.glassBorderSubtle)
                ReportRow("مانده خالص", report.netRial, hideAmounts, MaterialTheme.colorScheme.primary)
                ReportRow("تغییر نسبت به ماه قبل", report.netRial - report.prevMonthNetRial, hideAmounts, MaterialTheme.colorScheme.onSurfaceVariant)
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
    var sender by remember { mutableStateOf("") }
    var text by remember { mutableStateOf(prefillText) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull()?.let { content -> text = content }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("ورود پیامک بانکی") },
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
                    onClick = { filePicker.launch(arrayOf("text/*")) },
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
    var reason by remember { mutableStateOf(tx.reason) }
    var selectedCat by remember { mutableStateOf(tx.categoryId) }
    val bank = IranianBanks.byId(tx.bankId)
    val matchingCats = categories.filter { !it.hidden && (it.kind == tx.direction || it.kind == "NEUTRAL") }
    val suggestedName = categories.firstOrNull { it.id == tx.suggestedCategoryId }?.nameFa

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tx.merchantOrCounterparty.ifBlank { bank.nameFa }) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("مبلغ: ${Money.formatTomanFromRial(tx.amountRial, hideAmounts)}", fontWeight = FontWeight.Bold)
                Text("زمان: ${JalaliCalendar.formatDateTime(tx.occurredAt)}", style = MaterialTheme.typography.bodySmall)
                Text("کارت/حساب: ${PersianFormat.formatMaskedCardTail(tx.maskedTail)}", fontFamily = JetBrainsMonoFamily, style = MaterialTheme.typography.labelSmall)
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
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DefaultCategories.PREDEFINED_REASONS.take(6).forEach { chip ->
                        AssistChip(onClick = { reason = chip }, label = { Text(chip) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                Text("دسته‌بندی:", style = MaterialTheme.typography.labelMedium)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
        title = { Text("ویرایش حساب بانکی") },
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
