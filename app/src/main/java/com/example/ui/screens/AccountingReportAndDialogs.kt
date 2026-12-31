package com.example.ui.screens

import com.example.modules.accounting.BankCardInfo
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
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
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
import com.example.ui.components.rememberLocketDockBottomPadding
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
import com.example.ui.components.LocketCodeField
import com.example.ui.components.LocketTextField
import com.example.ui.components.PrivacyAmountText
import com.example.ui.components.SectionStatusView
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketMotion
import com.example.ui.theme.VazirmatnFamily


@Composable
internal fun MonthlyReportTab(
    vm: LocketViewModel,
    transactions: List<BankTransactionEntity>,
    accounts: List<BankAccountEntity>,
    categories: List<CategoryEntity>,
    hideAmounts: Boolean,
    onDrillIntoCategory: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val debts by vm.debts.collectAsStateWithLifecycle()
    val glass = LocalLocketGlass.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val today = remember { JalaliCalendar.today() }
    var viewYear by remember { mutableIntStateOf(today.year) }
    var viewMonth by remember { mutableIntStateOf(today.month) }
    var slideForward by remember { mutableStateOf(true) }
    var exporting by remember { mutableStateOf(false) }
    val report = remember(viewYear, viewMonth, transactions, categories) {
        vm.computeMonthlyReport(viewYear, viewMonth, transactions, categories)
    }
    val currentBalanceRial = remember(accounts) {
        com.example.modules.accounting.AccountingRepository.totalBalanceRial(accounts)
    }
    val forecast = remember(viewYear, viewMonth, currentBalanceRial, transactions, debts, today) {
        com.example.modules.accounting.CashflowForecastEngine.computeForecast(
            currentBalanceRial = currentBalanceRial,
            transactions = transactions,
            debts = debts,
            targetYear = viewYear,
            targetMonth = viewMonth,
            today = today
        )
    }

    // H-12: shared per-day total-of-latest-balances series (same as Home).
    val balanceSeries = remember(viewYear, viewMonth, transactions, accounts) {
        val (mStart, mEnd) = JalaliCalendar.monthBoundsMillis(viewYear, viewMonth)
        com.example.modules.accounting.BalanceSeries
            .perDayTotalLatestBalances(transactions, accounts, mStart, mEnd)
            .map { (day, total) -> day.day to total }
    }

    val shareLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        vm.clearExternalActivityExemption()
    }

    fun exportAndShare(asPdf: Boolean) {
        if (exporting) return
        exporting = true
        scope.launch {
            val shareIntent = runCatching {
                withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val file = if (asPdf) {
                        com.example.modules.accounting.MonthlyReportExporter.writePdfFile(
                            context, report, forecast, transactions, categories
                        )
                    } else {
                        com.example.modules.accounting.MonthlyReportExporter.writeCsvFile(context, report, transactions, categories)
                    }
                    val mime = if (asPdf) "application/pdf" else "text/csv"
                    val title = "گزارش ماهانه ${JalaliCalendar.monthName(viewMonth)} ${PersianFormat.toPersianDigits(viewYear.toString())}"
                    com.example.modules.accounting.MonthlyReportExporter.buildShareIntent(context, file, mime, title)
                }
            }.getOrNull()
            exporting = false
            if (shareIntent != null) {
                vm.markExternalActivityLaunched(com.example.ui.ExternalActivityKind.FILE_PICKER)
                runCatching {
                    shareLauncher.launch(android.content.Intent.createChooser(shareIntent, "اشتراک‌گذاری گزارش ماهانه"))
                }.onFailure {
                    vm.clearExternalActivityExemption()
                    vm.emitToast("برنامه‌ای برای اشتراک‌گذاری فایل پیدا نشد.")
                }
            } else {
                vm.emitToast("تولید فایل گزارش ناموفق بود.")
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = rememberLocketDockBottomPadding()),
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
                        slideForward = false
                        val p = JalaliCalendar.addMonths(JalaliDate(viewYear, viewMonth, 1), -1)
                        viewYear = p.year; viewMonth = p.month
                    }) { Icon(Icons.Rounded.KeyboardArrowRight, "ماه قبل") } // H-11: non-mirrored, RTL prev points right
                    AnimatedContent(
                        targetState = "${JalaliCalendar.monthName(viewMonth)} ${PersianFormat.toPersianDigits(viewYear.toString())}",
                        transitionSpec = {
                            val dir = if (slideForward) -1 else 1
                            (fadeIn(LocketMotion.smoothTween(180, animationsEnabled)) +
                                slideInHorizontally(LocketMotion.smoothTween(200, animationsEnabled)) { dir * it / 4 }) togetherWith
                                (fadeOut(LocketMotion.exitTween(120, animationsEnabled)) +
                                    slideOutHorizontally(LocketMotion.exitTween(120, animationsEnabled)) { -dir * it / 4 })
                        },
                        label = "report_month"
                    ) { label ->
                        Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    IconButton(onClick = {
                        slideForward = true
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
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        enabled = !exporting,
                        onClick = { exportAndShare(asPdf = false) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("report_export_csv")
                    ) {
                        Icon(Icons.Rounded.TableChart, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("خروجی CSV", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    FilledTonalButton(
                        enabled = !exporting,
                        onClick = { exportAndShare(asPdf = true) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("report_export_pdf")
                    ) {
                        Icon(Icons.Rounded.PictureAsPdf, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("گزارش چاپی PDF", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (viewYear == today.year && viewMonth == today.month) {
            item {
                GlassCard(accentTint = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag("report_forecast_card")) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "پیش‌بینی مانده پایان ماه",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        LocketBadgePill(
                            text = "${PersianFormat.formatInt(forecast.recurringBills.size)} تکرارشونده",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    ReportRow("موجودی فعلی حساب‌ها", forecast.currentBalanceRial, hideAmounts, MaterialTheme.colorScheme.onSurface)
                    ReportRow("پرداخت‌های تکرارشونده باقیمانده", -forecast.remainingRecurringRial, hideAmounts, glass.withdrawColor)
                    ReportRow(
                        "چک و بدهی سررسید (${PersianFormat.formatInt(forecast.dueDebtCount)})",
                        -forecast.dueDebtsAndChecksRial,
                        hideAmounts,
                        glass.warningColor
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = glass.glassBorderSubtle)
                    ReportRow(
                        "مانده برآوردی پایان ماه",
                        forecast.projectedEndOfMonthRial,
                        hideAmounts,
                        if (forecast.projectedEndOfMonthRial >= 0L) glass.depositColor else glass.withdrawColor
                    )
                    if (forecast.recurringBills.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        forecast.recurringBills.take(4).forEach { bill ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "${bill.merchantLabel} (حدود روز ${PersianFormat.formatInt(bill.expectedDayOfMonth)})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                                )
                                LocketBadgePill(
                                    text = if (bill.alreadyPaidThisMonth) "پرداخت‌شده" else Money.formatTomanFromRial(bill.averageAmountRial, hideAmounts),
                                    tint = if (bill.alreadyPaidThisMonth) glass.depositColor else glass.warningColor
                                )
                            }
                        }
                    }
                }
            }
        }
        if (balanceSeries.size >= 2) {
            item {
                var scrubbedIdx by remember(balanceSeries) { mutableStateOf<Int?>(null) }
                val activeDay = scrubbedIdx?.let { balanceSeries.getOrNull(it) }
                GlassCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("روند تراز روزانه کل حساب‌ها", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).padding(end = 8.dp))
                        if (activeDay != null) {
                            Text(
                                "روز ${PersianFormat.formatInt(activeDay.first)}: ${Money.formatTomanFromRial(activeDay.second, hideAmounts)}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Text(
                        "جمع آخرین موجودی اعلامی هر حساب در پایان هر روز • برای مشاهده مقدار دقیق، نمودار را لمس یا بکشید",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    val lineColor = MaterialTheme.colorScheme.primary
                    val seriesFloats = remember(balanceSeries) { balanceSeries.map { it.second.toFloat() } }
                    BalanceSparklineChart(
                        points = seriesFloats,
                        lineColor = lineColor,
                        selectedIndex = scrubbedIdx,
                        onSelectedIndexChange = { scrubbedIdx = it },
                        contentDescription = if (hideAmounts) {
                            "نمودار روند تراز روزانه از روز ${PersianFormat.formatInt(balanceSeries.first().first)} تا روز ${PersianFormat.formatInt(balanceSeries.last().first)}"
                        } else {
                            "نمودار روند تراز روزانه از روز ${PersianFormat.formatInt(balanceSeries.first().first)} تا روز ${PersianFormat.formatInt(balanceSeries.last().first)}، " +
                                "آخرین تراز ${Money.formatTomanFromRial(balanceSeries.last().second, false)}"
                        },
                        modifier = Modifier.fillMaxWidth().height(118.dp).testTag("report_balance_sparkline")
                    )
                    Spacer(Modifier.height(4.dp))
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                                Text("روز ${PersianFormat.formatInt(balanceSeries.first().first)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                                Text(Money.formatTomanFromRial(balanceSeries.last().second, hideAmounts), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = lineColor)
                            }
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                                Text("روز ${PersianFormat.formatInt(balanceSeries.last().first)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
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
                            animationSpec = LocketMotion.fluidSpring(animationsEnabled),
                            label = "cat_bar_$name"
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(role = Role.Button) { onDrillIntoCategory(name) }
                                .padding(vertical = 8.dp, horizontal = 4.dp)
                        ) {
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
internal fun ReportRow(label: String, rial: Long, hideAmounts: Boolean, valueColor: androidx.compose.ui.graphics.Color) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 8.dp))
        PrivacyAmountText(rial = rial, hideAmounts = hideAmounts, animateChanges = false, color = valueColor, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold))
    }
}

@Composable
internal fun SmsImportDialog(vm: LocketViewModel, prefillText: String, onDismiss: () -> Unit) {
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
                LocketCodeField(
                    value = sender,
                    onValueChange = { sender = it },
                    label = "سرشماره یا نام فرستنده (اختیاری)",
                    placeholder = "مثلاً 9830001234 یا Mellat",
                    keyboardType = KeyboardType.Text
                )
                LocketTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = "متن پیامک‌ها",
                    singleLine = false,
                    minLines = 4,
                    maxLines = 8,
                    showClearButton = false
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
                val animationsEnabled = LocalAnimationsEnabled.current
                val animatedProgress by animateFloatAsState(
                    targetValue = (progress.percent / 100f).coerceIn(0f, 1f),
                    animationSpec = LocketMotion.fluidSpring(animationsEnabled),
                    label = "sms_import_progress"
                )
                androidx.compose.animation.AnimatedVisibility(
                    visible = progress.active || progress.finished || progress.cancelled,
                    enter = androidx.compose.animation.expandVertically(LocketMotion.fluidSpring(animationsEnabled)) +
                        fadeIn(LocketMotion.smoothTween(180, animationsEnabled)),
                    exit = androidx.compose.animation.shrinkVertically(LocketMotion.exitTween(130, animationsEnabled)) +
                        fadeOut(LocketMotion.exitTween(100, animationsEnabled))
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LinearProgressIndicator(progress = { animatedProgress }, modifier = Modifier.fillMaxWidth())
                        Text(
                            "جدید: ${PersianFormat.formatInt(progress.addedTransactions)} • بررسی: ${PersianFormat.formatInt(progress.queuedForReview)} • تکراری: ${PersianFormat.formatInt(progress.skippedDuplicates)}",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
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
internal fun TransactionDetailDialog(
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
                        PersianFormat.formatCardTail(tx.maskedTail, hideAmounts),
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
                LocketTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = "علت یا یادداشت تراکنش",
                    singleLine = true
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
        confirmButton = { Button(onClick = { onSave(selectedCat, reason) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("ذخیره") } },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("بستن") } }
    )
}

@Composable
internal fun EditBankAccountDialog(
    account: BankAccountEntity,
    onDismiss: () -> Unit,
    onSave: (BankAccountEntity) -> Unit
) {
    val initialName = remember(account) { accountTitle(account) }
    var name by remember { mutableStateOf(initialName) }
    var card by remember { mutableStateOf(account.cardNumber) }
    var accountNo by remember { mutableStateOf(account.accountNumber) }
    var iban by remember { mutableStateOf(account.iban) }
    var expiry by remember { mutableStateOf(account.expiry) }
    var cvv by remember { mutableStateOf(account.cvv2) }
    val cardError = BankCardInfo.cardError(card)
    val ibanError = BankCardInfo.ibanError(iban)
    val expiryError = BankCardInfo.expiryError(expiry)
    val cvvError = BankCardInfo.cvvError(cvv)
    val valid = listOf(cardError, ibanError, expiryError, cvvError).all { it == null }
    val number = KeyboardOptions(keyboardType = KeyboardType.Number)
    var includeInTotal by remember { mutableStateOf(account.includeInTotal) }
    var hidden by remember { mutableStateOf(account.hidden) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = LocketDialogShape,
        title = { Text("ویرایش حساب بانکی", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                LocketTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = "نام حساب",
                    singleLine = true
                )
                LocketTextField(
                    value = card,
                    onValueChange = { card = BankCardInfo.digits(it, 16) },
                    label = "شماره کارت",
                    errorText = cardError,
                    keyboardOptions = number,
                    testTag = "edit_card_number"
                )
                LocketTextField(
                    value = accountNo,
                    onValueChange = { accountNo = BankCardInfo.accountNumber(it) },
                    label = "شماره حساب",
                    keyboardOptions = number,
                    testTag = "edit_account_number"
                )
                LocketTextField(
                    value = iban,
                    onValueChange = { iban = BankCardInfo.ibanDigits(it) },
                    label = "شماره شبا (بدون IR)",
                    errorText = ibanError,
                    keyboardOptions = number,
                    testTag = "edit_iban"
                )
                LocketTextField(
                    value = expiry,
                    onValueChange = { expiry = BankCardInfo.digits(it, 4) },
                    label = "تاریخ انقضا (سال و ماه، مثل 0807)",
                    errorText = expiryError,
                    keyboardOptions = number,
                    testTag = "edit_expiry"
                )
                LocketTextField(
                    value = cvv,
                    onValueChange = { cvv = BankCardInfo.digits(it, 4) },
                    label = "CVV2",
                    errorText = cvvError,
                    keyboardOptions = number,
                    testTag = "edit_cvv2"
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
            Button(
                onClick = {
                    val typed = name.trim()
                    onSave(
                        account.copy(
                            // An untouched name stays as stored.
                            displayName = if (typed.isBlank() || typed == initialName) account.displayName else typed,
                            includeInTotal = includeInTotal,
                            hidden = hidden,
                            cardNumber = card,
                            accountNumber = accountNo,
                            iban = iban,
                            expiry = expiry,
                            cvv2 = cvv
                        )
                    )
                },
                enabled = valid,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("ذخیره")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("انصراف") } }
    )
}
