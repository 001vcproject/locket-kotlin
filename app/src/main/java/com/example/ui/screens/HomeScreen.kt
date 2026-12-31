package com.example.ui.screens

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.util.JalaliCalendar
import com.example.core.util.Money
import com.example.core.util.PersianFormat
import com.example.modules.accounting.AccountingRepository
import com.example.modules.accounting.IranianBanks
import com.example.ui.LocketViewModel
import com.example.ui.components.AnimatedEntrance
import com.example.ui.components.rememberLocketDockBottomPadding
import com.example.ui.components.GlassCard
import com.example.ui.components.GroupedListCard
import com.example.ui.components.LocketBadgePill
import com.example.ui.components.LocketDialogShape
import com.example.ui.components.LocketIconTile
import com.example.ui.components.LocketListDivider
import com.example.ui.components.LocketListRow
import com.example.ui.components.LocketMonogramTile
import com.example.ui.components.LocketRatioBar
import com.example.ui.components.LocketSectionHeader
import com.example.ui.components.PrivacyAmountText
import com.example.ui.components.SectionStatusView
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketColors
import com.example.ui.theme.LocketMotion

@Composable
fun HomeScreen(vm: LocketViewModel, onOpenSearch: () -> Unit, onOpenAlerts: () -> Unit) {
    val profile by vm.profile.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val accounts by vm.bankAccounts.collectAsStateWithLifecycle()
    val transactions by vm.transactions.collectAsStateWithLifecycle()
    val alerts by vm.alerts.collectAsStateWithLifecycle()
    val senders by vm.senders.collectAsStateWithLifecycle()
    val discrepancies by vm.discrepancies.collectAsStateWithLifecycle()
    val reminders by vm.reminders.collectAsStateWithLifecycle()
    val debts by vm.debts.collectAsStateWithLifecycle()
    val linkSuggestions by vm.linkSuggestions.collectAsStateWithLifecycle()
    val syncStatus by vm.syncStatus.collectAsStateWithLifecycle()
    val otherAssets by vm.otherAssets.collectAsStateWithLifecycle()
    val marketRates by vm.marketRates.collectAsStateWithLifecycle()
    val marketRatesStatus by vm.marketRatesStatus.collectAsStateWithLifecycle()
    val glass = LocalLocketGlass.current

    val otherAssetsValuation = remember(otherAssets, marketRates) {
        if (otherAssets.isEmpty()) null
        else com.example.modules.assets.OtherAssetsRepository.computePortfolioValuation(otherAssets, marketRates)
    }

    val today = remember { JalaliCalendar.today() }
    val (monthStart, monthEnd) = remember(today) { JalaliCalendar.monthBoundsMillis(today.year, today.month) }
    val monthTxs = remember(transactions, monthStart, monthEnd) {
        transactions.filter { !it.deleted && !it.isInternalTransfer && !it.isAdjustment && it.occurredAt in monthStart..monthEnd }
    }
    val totalBalanceRial = remember(accounts) { AccountingRepository.totalBalanceRial(accounts) }
    val monthInRial = remember(monthTxs) { monthTxs.filter { it.direction == "IN" }.sumOf { it.amountRial } }
    val monthOutRial = remember(monthTxs) { monthTxs.filter { it.direction == "OUT" }.sumOf { it.amountRial } }
    val monthNetRial = monthInRial - monthOutRial
    val unreadAlerts = alerts.count { !it.read }
    val attentionItems = remember(transactions, alerts, senders, discrepancies, reminders, debts, linkSuggestions) {
        vm.buildAttentionItems()
    }
    var showRoundingInfo by remember { mutableStateOf(false) }
    var showSyncDiagnostics by remember { mutableStateOf(false) }
    val hasLocalData = transactions.isNotEmpty() || reminders.isNotEmpty() || debts.isNotEmpty()
    val nowMillis = remember { System.currentTimeMillis() }
    val backupAgeMs = if (settings.lastBackupAtMillis > 0L) nowMillis - settings.lastBackupAtMillis else Long.MAX_VALUE
    val recentlyDismissed = settings.backupNudgeDismissedAtMillis > 0L &&
        (nowMillis - settings.backupNudgeDismissedAtMillis) < 7L * 24 * 60 * 60 * 1000L
    val showBackupNudge = hasLocalData && backupAgeMs > 30L * 24 * 60 * 60 * 1000L && !recentlyDismissed

    // H-12: per-day total of latest balances across included accounts
    // (never raw resulting balances mixed between accounts).
    val trendPoints = remember(transactions, accounts) {
        com.example.modules.accounting.BalanceSeries
            .perDayTotalLatestBalances(transactions, accounts)
            .takeLast(16)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = rememberLocketDockBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Polished Header with glowing avatar, greeting, date, and glass action icons
        item {
            AnimatedEntrance(delayMs = 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = profile?.avatarInitial.orEmpty().ifBlank { "ل" },
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = profile?.displayName.orEmpty().ifBlank { "لاکت" },
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = today.formatLong(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        val animationsEnabled = LocalAnimationsEnabled.current
                        IconButton(
                            onClick = { vm.updateSyncableSettings { it.copy(hideAmounts = !it.hideAmounts) } },
                            modifier = Modifier.testTag("toggle_privacy")
                        ) {
                            androidx.compose.animation.AnimatedContent(
                                targetState = settings.hideAmounts,
                                transitionSpec = {
                                    androidx.compose.animation.ContentTransform(
                                        targetContentEnter = androidx.compose.animation.fadeIn(LocketMotion.smoothTween(140, animationsEnabled)) +
                                            androidx.compose.animation.scaleIn(initialScale = 0.8f, animationSpec = LocketMotion.snappySpring(animationsEnabled)),
                                        initialContentExit = androidx.compose.animation.fadeOut(LocketMotion.exitTween(90, animationsEnabled)) +
                                            androidx.compose.animation.scaleOut(targetScale = 0.8f, animationSpec = LocketMotion.exitTween(90, animationsEnabled))
                                    )
                                },
                                label = "home_privacy_icon"
                            ) { hidden ->
                                Icon(
                                    if (hidden) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = if (hidden) "نمایش مبالغ" else "مخفی کردن مبالغ"
                                )
                            }
                        }
                        HeaderGlassIconButton(
                            icon = Icons.Rounded.Search,
                            contentDescription = "جستجوی سراسری",
                            onClick = onOpenSearch,
                            modifier = Modifier.testTag("open_search")
                        )
                        IconButton(onClick = onOpenAlerts, modifier = Modifier.testTag("open_alerts")) {
                            BadgedBox(badge = {
                                androidx.compose.animation.AnimatedVisibility(
                                    visible = unreadAlerts > 0,
                                    enter = androidx.compose.animation.fadeIn(LocketMotion.smoothTween(140, animationsEnabled)) +
                                        androidx.compose.animation.scaleIn(initialScale = 0.5f, animationSpec = LocketMotion.snappySpring(animationsEnabled)),
                                    exit = androidx.compose.animation.fadeOut(LocketMotion.exitTween(100, animationsEnabled)) +
                                        androidx.compose.animation.scaleOut(targetScale = 0.5f, animationSpec = LocketMotion.exitTween(100, animationsEnabled))
                                ) {
                                    Badge { Text(PersianFormat.formatInt(unreadAlerts)) }
                                }
                            }) {
                                Icon(Icons.Rounded.Notifications, contentDescription = "مرکز اعلان‌ها")
                            }
                        }
                    }
                }
            }
        }

        // Flagship Sapphire-Indigo Liquid Glass Hero Balance Card
        item {
            AnimatedEntrance(delayMs = 45) {
                val heroShape = RoundedCornerShape(30.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(heroShape)
                        .background(
                            Brush.linearGradient(
                                listOf(glass.heroStart, glass.heroEnd)
                            )
                        )
                        .border(
                            width = 1.dp,
                            brush = Brush.verticalGradient(
                                listOf(Color.White.copy(alpha = 0.32f), Color.White.copy(alpha = 0.06f))
                            ),
                            shape = heroShape
                        )
                        .padding(22.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "موجودی کل حساب‌ها",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.82f),
                            fontWeight = FontWeight.Medium
                        )
                        IconButton(onClick = { showRoundingInfo = true }) {
                            Icon(
                                Icons.Rounded.Info,
                                "توضیح تبدیل ریال به تومان",
                                tint = Color.White.copy(alpha = 0.78f),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    PrivacyAmountText(
                        rial = totalBalanceRial,
                        hideAmounts = settings.hideAmounts,
                        color = Color.White,
                        style = MaterialTheme.typography.displayLarge.copy(fontSize = 32.sp, fontWeight = FontWeight.Bold)
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.12f))
                            .clickable(role = Role.Button) { showSyncDiagnostics = true }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .testTag("home_sync_status_pill")
                    ) {
                        val syncIcon = when (syncStatus.kind) {
                            com.example.core.account.SyncStateKind.MOCK_UP_TO_DATE -> Icons.Rounded.CloudDone
                            com.example.core.account.SyncStateKind.SYNCING,
                            com.example.core.account.SyncStateKind.QUEUED_WAITING,
                            com.example.core.account.SyncStateKind.WAITING_WIFI -> Icons.Rounded.CloudQueue
                            else -> Icons.Rounded.CloudOff
                        }
                        Icon(
                            syncIcon,
                            contentDescription = "مشاهده جزئیات همگام‌سازی",
                            modifier = Modifier.size(13.dp),
                            tint = Color.White.copy(alpha = 0.85f)
                        )
                        Text(
                            text = syncStatus.labelFa,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (syncStatus.quarantinedCount > 0) {
                            Icon(
                                Icons.Rounded.WarningAmber,
                                contentDescription = "موارد قرنطینه‌شده",
                                modifier = Modifier.size(13.dp),
                                tint = glass.warningColor
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MiniSummaryPill(
                            label = "واریز این ماه",
                            icon = Icons.Rounded.ArrowDownward,
                            rial = monthInRial,
                            hideAmounts = settings.hideAmounts,
                            color = Color.White,
                            onDarkHero = true,
                            modifier = Modifier.weight(1f)
                        )
                        MiniSummaryPill(
                            label = "برداشت این ماه",
                            icon = Icons.Rounded.ArrowUpward,
                            rial = monthOutRial,
                            hideAmounts = settings.hideAmounts,
                            color = Color.White.copy(alpha = 0.90f),
                            onDarkHero = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    val heroAnimEnabled = LocalAnimationsEnabled.current
                    androidx.compose.animation.AnimatedContent(
                        targetState = !settings.hideAmounts && (monthInRial > 0L || monthOutRial > 0L),
                        transitionSpec = {
                            androidx.compose.animation.ContentTransform(
                                targetContentEnter = androidx.compose.animation.fadeIn(LocketMotion.smoothTween(180, heroAnimEnabled)),
                                initialContentExit = androidx.compose.animation.fadeOut(LocketMotion.exitTween(110, heroAnimEnabled))
                            )
                        },
                        label = "hero_ratio_bar_swap"
                    ) { showRatio ->
                        Column {
                            if (showRatio) {
                                LocketRatioBar(
                                    primaryValue = monthInRial,
                                    secondaryValue = monthOutRial,
                                    primaryColor = Color.White.copy(alpha = 0.90f),
                                    secondaryColor = Color.White.copy(alpha = 0.36f),
                                    height = 5.dp,
                                    trackColor = Color.White.copy(alpha = 0.14f)
                                )
                            } else {
                                HorizontalDivider(color = Color.White.copy(alpha = 0.14f))
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "تراز ${JalaliCalendar.monthName(today.month)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.80f)
                        )
                        PrivacyAmountText(
                            rial = monthNetRial,
                            hideAmounts = settings.hideAmounts,
                            showSign = true,
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
            }
        }

        // Calm, dismissible 30-day local backup nudge
        if (showBackupNudge) {
            item {
                AnimatedEntrance(delayMs = 55) {
                    GlassCard(padding = 14.dp, modifier = Modifier.testTag("home_backup_nudge")) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            LocketIconTile(
                                Icons.Rounded.Backup,
                                glass.mintText,
                                size = 38.dp,
                                iconSize = 19.dp,
                                cornerRadius = 12.dp
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "پشتیبان محلی توصیه می‌شود",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    if (settings.lastBackupAtMillis == 0L)
                                        "هنوز فایل پشتیبان رمزنگاری‌شده نساخته‌اید."
                                    else
                                        "بیش از ۳۰ روز از آخرین پشتیبان محلی گذشته است.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { vm.dismissBackupNudge() }) {
                                Icon(Icons.Rounded.Close, "بستن یادآوری پشتیبان", modifier = Modifier.size(18.dp))
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                onClick = { vm.navigate(com.example.ui.LocketDeepLink.Settings) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("ساخت پشتیبان در تنظیمات")
                            }
                        }
                    }
                }
            }
        }

        // Needs Attention directly below total balance when actionable
        if (attentionItems.isNotEmpty()) {
            item {
                LocketSectionHeader(
                    title = "نیازمند توجه شما",
                    count = attentionItems.size,
                    accentColor = glass.warningColor
                )
            }
            item {
                AnimatedEntrance(delayMs = 80) {
                    GroupedListCard {
                        attentionItems.forEachIndexed { idx, item ->
                            val tone = if (item.isUrgent) glass.warningColor else MaterialTheme.colorScheme.primary
                            LocketListRow(
                                title = item.title,
                                subtitle = item.subtitle,
                                badgeText = if (item.isUrgent) "فوری" else null,
                                badgeTint = tone,
                                leading = {
                                    LocketIconTile(
                                        icon = if (item.isUrgent) Icons.Rounded.PriorityHigh else Icons.Rounded.Schedule,
                                        tint = tone
                                    )
                                },
                                showChevron = true,
                                onClick = { vm.navigate(item.targetRoute) }
                            )
                            if (idx < attentionItems.lastIndex) LocketListDivider()
                        }
                    }
                }
            }
        }

        // Quick Actions Strip
        item {
            AnimatedEntrance(delayMs = 100) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    QuickActionTile(
                        icon = Icons.Rounded.AddComment,
                        label = "پیامک",
                        tint = glass.cyanText,
                        modifier = Modifier.weight(1f),
                        onClick = { vm.navigate(com.example.ui.LocketDeepLink.AccountingImport) }
                    )
                    QuickActionTile(
                        icon = Icons.AutoMirrored.Rounded.MenuBook,
                        label = "یادداشت",
                        tint = glass.mintText,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            vm.navigate(
                                com.example.ui.LocketDeepLink.NotebookNotes(createNew = true)
                            )
                        }
                    )
                    QuickActionTile(
                        icon = Icons.Rounded.Alarm,
                        label = "یادآور",
                        tint = glass.amberText,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            vm.navigate(
                                com.example.ui.LocketDeepLink.NotebookReminders(createNew = true)
                            )
                        }
                    )
                    QuickActionTile(
                        icon = Icons.Rounded.Shield,
                        label = "گاوصندوق",
                        tint = glass.violetText,
                        modifier = Modifier.weight(1f),
                        onClick = { vm.navigate(com.example.ui.LocketDeepLink.Vault()) }
                    )
                }
            }
        }

        // «تراکنش‌های اخیر» directly beneath shortcuts for fast dashboard scanning
        item {
            LocketSectionHeader(
                title = "تراکنش‌های اخیر",
                count = transactions.size.takeIf { it > 0 },
                actionLabel = "مشاهده همه",
                onAction = { vm.selectTab("accounting") }
            )
        }
        val recent = transactions.take(5)
        if (recent.isEmpty()) {
            item {
                AnimatedEntrance(delayMs = 115) {
                    com.example.ui.components.InlineLedgerEmptyState(
                        icon = Icons.Rounded.AccountBalanceWallet,
                        title = "هنوز تراکنشی ثبت نشده است",
                        description = "پیامک‌های بانکی خود را از بخش حسابداری جای‌گذاری یا با لاکت به اشتراک بگذارید.",
                        actionLabel = "رفتن به حسابداری",
                        onAction = { vm.selectTab("accounting") }
                    )
                }
            }
        } else {
            item {
                AnimatedEntrance(delayMs = 115) {
                    GroupedListCard {
                        recent.forEachIndexed { idx, tx ->
                            val bank = IranianBanks.byId(tx.bankId)
                            LocketListRow(
                                title = tx.merchantOrCounterparty.ifBlank { bank.nameFa },
                                subtitle = JalaliCalendar.relativeDayLabel(tx.occurredAt) + " • " + JalaliCalendar.formatTime(tx.occurredAt) + " • " + bank.shortNameFa,
                                badgeText = if (tx.isInternalTransfer) "داخلی" else null,
                                badgeTint = MaterialTheme.colorScheme.onSurfaceVariant,
                                leading = {
                                    LocketMonogramTile(letter = bank.shortNameFa, tint = bank.color)
                                },
                                trailing = {
                                    PrivacyAmountText(
                                        rial = if (tx.direction == "OUT") -tx.amountRial else tx.amountRial,
                                        hideAmounts = settings.hideAmounts,
                                        showSign = true,
                                        animateChanges = false,
                                        color = when (tx.direction) {
                                            "IN" -> glass.depositColor
                                            "OUT" -> glass.withdrawColor
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                    )
                                },
                                onClick = {
                                    vm.navigate(
                                        com.example.ui.LocketDeepLink.AccountingTransaction(tx.id)
                                    )
                                }
                            )
                            if (idx < recent.lastIndex) LocketListDivider()
                        }
                    }
                }
            }
        }

        // «نرخ روز» live market rates card (TGJU)
        item(key = "home_daily_rates") {
            AnimatedEntrance(delayMs = 135) {
                DailyRatesCard(
                    rates = marketRates,
                    status = marketRatesStatus,
                    otherAssetsValuation = otherAssetsValuation,
                    hideAmounts = settings.hideAmounts,
                    onRefresh = { vm.refreshMarketRates(force = true) },
                    onOpenOtherAssets = { vm.navigate(com.example.ui.LocketDeepLink.AccountingOtherAssets) }
                )
            }
        }

        if (trendPoints.size >= 2 && !settings.hideAmounts) {
            item {
                AnimatedEntrance(delayMs = 150) {
                    var scrubbedIndex by remember(trendPoints) { mutableStateOf<Int?>(null) }
                    GlassCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("روند موجودی واقعی", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            val activePair = scrubbedIndex?.let { trendPoints.getOrNull(it) }
                            if (activePair != null) {
                                Text(
                                    "${activePair.first.formatShort()} • ${Money.formatTomanFromRial(activePair.second, false)}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            } else {
                                Text(
                                    "${PersianFormat.formatInt(trendPoints.size)} نقطه • لمس برای جزئیات",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        val pointRials = remember(trendPoints) { trendPoints.map { it.second } }
                        val floatPoints = remember(pointRials) { pointRials.map { it.toFloat() } }
                        val minRial = remember(pointRials) { pointRials.minOrNull() ?: 0L }
                        val maxRial = remember(pointRials) { pointRials.maxOrNull() ?: 0L }
                        BalanceSparklineChart(
                            points = floatPoints,
                            lineColor = MaterialTheme.colorScheme.primary,
                            selectedIndex = scrubbedIndex,
                            onSelectedIndexChange = { scrubbedIndex = it },
                            contentDescription = "نمودار روند موجودی از " +
                                "${trendPoints.first().first.formatLong()} تا ${trendPoints.last().first.formatLong()}، " +
                                "از ${Money.formatTomanFromRial(pointRials.first(), false)} تا " +
                                "${Money.formatTomanFromRial(pointRials.last(), false)}، " +
                                "کمینه ${Money.formatTomanFromRial(minRial, false)}، " +
                                "بیشینه ${Money.formatTomanFromRial(maxRial, false)}",
                            modifier = Modifier.fillMaxWidth().height(110.dp).testTag("home_balance_sparkline")
                        )
                        // Standard LTR chronological axis: earliest day on the left,
                        // latest day on the right, matching the chart coordinates.
                        Spacer(Modifier.height(6.dp))
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                                    Text(
                                        "${PersianFormat.formatInt(trendPoints.first().first.day)} ${JalaliCalendar.monthName(trendPoints.first().first.month)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                                    Text(
                                        "${PersianFormat.formatInt(trendPoints.last().first.day)} ${JalaliCalendar.monthName(trendPoints.last().first.month)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        if (pointRials.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "کمینه: ${Money.formatTomanFromRial(minRial, false)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    "بیشینه: ${Money.formatTomanFromRial(maxRial, false)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSyncDiagnostics) {
        SyncDiagnosticsSheet(vm = vm, onDismiss = { showSyncDiagnostics = false })
    }

    if (showRoundingInfo) {
        AlertDialog(
            onDismissRequest = { showRoundingInfo = false },
            shape = LocketDialogShape,
            title = { Text("نحوه محاسبه و نمایش تومان", fontWeight = FontWeight.Bold) },
            text = { Text(Money.ROUNDING_EXPLANATION_FA) },
            confirmButton = { TextButton(onClick = { showRoundingInfo = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("متوجه شدم") } }
        )
    }
}

@Composable
private fun HeaderGlassIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    IconButton(onClick = onClick, modifier = modifier) {
        Icon(icon, contentDescription = contentDescription)
    }
}

@Composable
private fun QuickActionTile(
    icon: ImageVector,
    label: String,
    tint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val glass = LocalLocketGlass.current
    val animationsEnabled = com.example.ui.theme.LocalAnimationsEnabled.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scaleState = animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = LocketMotion.bouncySpring(animationsEnabled),
        label = "quick_action_scale"
    )
    Column(
        modifier = modifier
            .heightIn(min = 48.dp)
            .graphicsLayer {
                val s = scaleState.value
                scaleX = s
                scaleY = s
            }
            .clip(RoundedCornerShape(16.dp))
            .clickable(interactionSource = interaction, indication = ripple(color = tint.copy(alpha = 0.20f)), role = Role.Button, onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(tint.copy(alpha = if (glass.isDark) 0.16f else 0.11f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(21.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MiniSummaryPill(
    label: String,
    icon: ImageVector,
    rial: Long,
    hideAmounts: Boolean,
    color: Color,
    onDarkHero: Boolean = false,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (onDarkHero) Color.White.copy(alpha = 0.11f) else color.copy(alpha = 0.12f))
            .border(
                1.dp,
                if (onDarkHero) Color.White.copy(alpha = 0.16f) else color.copy(alpha = 0.20f),
                RoundedCornerShape(18.dp)
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, color = color, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        PrivacyAmountText(
            rial = rial,
            hideAmounts = hideAmounts,
            color = if (onDarkHero) Color.White else MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
        )
    }
}

/** Smooth cubic Bézier sparkline with cached paths (drawWithCache) and animated draw-in sweep. */
@Composable
internal fun BalanceSparklineChart(
    points: List<Float>,
    lineColor: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    selectedIndex: Int? = null,
    onSelectedIndexChange: ((Int?) -> Unit)? = null
) {
    val glass = LocalLocketGlass.current
    val animationsEnabled = LocalAnimationsEnabled.current
    // Saveable: scrolling the chart out of the list must not replay the sweep.
    var played by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf(!animationsEnabled)
    }
    val sweepState = animateFloatAsState(
        targetValue = if (played) 1f else 0f,
        animationSpec = if (animationsEnabled) tween(durationMillis = 680, easing = LocketMotion.FluidEase) else androidx.compose.animation.core.snap(),
        label = "sparkline_sweep"
    )
    LaunchedEffect(points, animationsEnabled) { played = true }

    val currentSelectedIndex by rememberUpdatedState(selectedIndex)
    val currentOnSelectedIndexChange by rememberUpdatedState(onSelectedIndexChange)

    val interactiveModifier = if (onSelectedIndexChange != null && points.size >= 2) {
        Modifier
            .pointerInput(points.size) {
                detectTapGestures { offset ->
                    val idx = computeSparklineIndexForX(offset.x, points.size, size.width.toFloat())
                    currentOnSelectedIndexChange?.invoke(if (idx == currentSelectedIndex) null else idx)
                }
            }
            .pointerInput(points.size) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        currentOnSelectedIndexChange?.invoke(
                            computeSparklineIndexForX(offset.x, points.size, size.width.toFloat())
                        )
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        currentOnSelectedIndexChange?.invoke(
                            computeSparklineIndexForX(change.position.x, points.size, size.width.toFloat())
                        )
                    },
                    onDragEnd = { /* keep selected readout visible for calm inspection */ }
                )
            }
    } else Modifier

    Spacer(
        modifier = modifier
            .then(
                if (contentDescription != null) {
                    Modifier.semantics { this.contentDescription = contentDescription }
                } else Modifier
            )
            .then(interactiveModifier)
            .drawWithCache {
            if (points.size < 2) {
                return@drawWithCache onDrawBehind {}
            }
            val minV = points.minOrNull() ?: 0f
            val maxV = points.maxOrNull() ?: 1f
            val range = (maxV - minV).coerceAtLeast(1f)
            val padY = 14f
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 10f))
            // Standard LTR chronological axis: earliest point on the left (0),
            // latest point on the right (width), matching the LTR axis labels.
            val coords = points.mapIndexed { idx, v ->
                val x = computeSparklineX(idx, points.size, size.width)
                val y = size.height - ((v - minV) / range) * (size.height - padY * 2f) - padY
                Offset(x, y)
            }
            val strokePath = Path().apply {
                moveTo(coords.first().x, coords.first().y)
                for (i in 0 until coords.lastIndex) {
                    val p0 = coords[i]
                    val p1 = coords[i + 1]
                    val cx = (p0.x + p1.x) / 2f
                    cubicTo(cx, p0.y, cx, p1.y, p1.x, p1.y)
                }
            }
            val fillPath = Path().apply {
                addPath(strokePath)
                lineTo(coords.last().x, size.height)
                lineTo(coords.first().x, size.height)
                close()
            }
            val fillBrush = Brush.verticalGradient(
                colors = listOf(lineColor.copy(alpha = 0.28f), Color.Transparent)
            )
            val strokeStyle = Stroke(width = 5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val last = coords.last()
            val highlight = selectedIndex?.let { coords.getOrNull(it) }

            onDrawBehind {
                val sweep = sweepState.value
                for (i in 0..2) {
                    val gy = padY + (size.height - padY * 2f) * (i / 2f)
                    drawLine(
                        color = glass.glassBorderSubtle,
                        start = Offset(0f, gy),
                        end = Offset(size.width, gy),
                        strokeWidth = 1f,
                        pathEffect = dashEffect
                    )
                }
                clipRect(right = size.width * sweep) {
                    drawPath(path = fillPath, brush = fillBrush)
                    drawPath(path = strokePath, color = lineColor, style = strokeStyle)
                }
                if (highlight != null) {
                    drawLine(
                        color = lineColor.copy(alpha = 0.45f),
                        start = Offset(highlight.x, 0f),
                        end = Offset(highlight.x, size.height),
                        strokeWidth = 2f,
                        pathEffect = dashEffect
                    )
                    drawCircle(color = lineColor.copy(alpha = 0.28f), radius = 16f, center = highlight)
                    drawCircle(color = Color.White, radius = 8f, center = highlight)
                    drawCircle(color = lineColor, radius = 5.5f, center = highlight)
                } else if (sweep > 0.96f) {
                    drawCircle(color = lineColor.copy(alpha = 0.26f), radius = 14f, center = last)
                    drawCircle(color = Color.White, radius = 7f, center = last)
                    drawCircle(color = lineColor, radius = 5f, center = last)
                }
            }
        }
    )
}

/** Standard LTR x-coordinate mapping for time-series sparklines (index 0 at left edge). */
internal fun computeSparklineX(index: Int, count: Int, width: Float): Float {
    if (count <= 1) return 0f
    return width * (index.toFloat() / (count - 1).toFloat())
}

/** Inverse LTR mapping: maps a touch x-coordinate to the nearest sparkline point index. */
internal fun computeSparklineIndexForX(x: Float, count: Int, width: Float): Int {
    if (count <= 1 || width <= 0f) return 0
    val clamped = (x / width).coerceIn(0f, 1f)
    return kotlin.math.round(clamped * (count - 1)).toInt().coerceIn(0, count - 1)
}
