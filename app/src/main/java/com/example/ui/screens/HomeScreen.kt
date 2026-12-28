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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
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
import com.example.ui.components.GlassCard
import com.example.ui.components.PrivacyAmountText
import com.example.ui.components.SectionStatusView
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
    val glass = LocalLocketGlass.current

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

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 120.dp),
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
                                .size(46.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.linearGradient(
                                        listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary)
                                    )
                                )
                                .border(1.5.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = profile?.avatarInitial.orEmpty().ifBlank { "ل" },
                                color = Color.White,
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
                        HeaderGlassIconButton(
                            icon = if (settings.hideAmounts) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = if (settings.hideAmounts) "نمایش مبالغ" else "مخفی کردن مبالغ",
                            onClick = { vm.settingsStore.update { it.copy(hideAmounts = !it.hideAmounts) } },
                            modifier = Modifier.testTag("toggle_privacy")
                        )
                        HeaderGlassIconButton(
                            icon = Icons.Rounded.Search,
                            contentDescription = "جستجوی سراسری",
                            onClick = onOpenSearch,
                            modifier = Modifier.testTag("open_search")
                        )
                        IconButton(onClick = onOpenAlerts, modifier = Modifier.testTag("open_alerts")) {
                            BadgedBox(badge = { if (unreadAlerts > 0) Badge { Text(PersianFormat.formatInt(unreadAlerts)) } }) {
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF7DD3FC))
                            )
                            Text(
                                "موجودی کل حساب‌ها",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White.copy(alpha = 0.80f),
                                fontWeight = FontWeight.Medium
                            )
                        }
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
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.12f))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            Icons.Rounded.CloudOff,
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            tint = Color.White.copy(alpha = 0.85f)
                        )
                        Text(
                            text = syncStatus.labelFa,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.85f)
                        )
                    }
                    Spacer(Modifier.height(18.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MiniSummaryPill(
                            label = "واریز این ماه",
                            icon = Icons.Rounded.ArrowDownward,
                            rial = monthInRial,
                            hideAmounts = settings.hideAmounts,
                            color = Color(0xFF6EE7B7),
                            onDarkHero = true,
                            modifier = Modifier.weight(1f)
                        )
                        MiniSummaryPill(
                            label = "برداشت این ماه",
                            icon = Icons.Rounded.ArrowUpward,
                            rial = monthOutRial,
                            hideAmounts = settings.hideAmounts,
                            color = Color(0xFFFDA4AF),
                            onDarkHero = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    HorizontalDivider(color = Color.White.copy(alpha = 0.14f))
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "تراز ${JalaliCalendar.monthName(today.month)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.78f)
                        )
                        PrivacyAmountText(
                            rial = monthNetRial,
                            hideAmounts = settings.hideAmounts,
                            showSign = true,
                            color = if (monthNetRial >= 0) Color(0xFF6EE7B7) else Color(0xFFFDA4AF),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
            }
        }

        // Liquid Quick Actions Strip
        item {
            AnimatedEntrance(delayMs = 100) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    QuickActionTile(
                        icon = Icons.Rounded.AddComment,
                        label = "پیامک",
                        tint = LocketColors.LiquidCyan,
                        modifier = Modifier.weight(1f),
                        onClick = { vm.selectTab("accounting") }
                    )
                    QuickActionTile(
                        icon = Icons.AutoMirrored.Rounded.MenuBook,
                        label = "یادداشت",
                        tint = LocketColors.AuroraMint,
                        modifier = Modifier.weight(1f),
                        onClick = { vm.selectTab("notebook") }
                    )
                    QuickActionTile(
                        icon = Icons.Rounded.Alarm,
                        label = "یادآور",
                        tint = LocketColors.SolarAmber,
                        modifier = Modifier.weight(1f),
                        onClick = { vm.selectTab("notebook") }
                    )
                    QuickActionTile(
                        icon = Icons.Rounded.Shield,
                        label = "گاوصندوق",
                        tint = LocketColors.IrisViolet,
                        modifier = Modifier.weight(1f),
                        onClick = { vm.selectTab("vault") }
                    )
                }
            }
        }

        // Animated Cubic Bézier Balance Trend Chart
        val trendPoints = transactions.filter { it.resultingBalanceRial != null }.sortedBy { it.occurredAt }.takeLast(16)
        if (trendPoints.size >= 2 && !settings.hideAmounts) {
            item {
                AnimatedEntrance(delayMs = 130) {
                    GlassCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("روند موجودی واقعی", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(
                                "${PersianFormat.formatInt(trendPoints.size)} نقطه",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        val pointRials = trendPoints.mapNotNull { it.resultingBalanceRial }
                        BalanceSparklineChart(
                            points = pointRials.map { it.toFloat() },
                            lineColor = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth().height(110.dp)
                        )
                        if (pointRials.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "کمینه: ${Money.formatTomanFromRial(pointRials.min(), false)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    "بیشینه: ${Money.formatTomanFromRial(pointRials.max(), false)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        // Attention List
        if (attentionItems.isNotEmpty()) {
            item {
                Text(
                    "نیازمند توجه شما",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            items(attentionItems, key = { it.id }) { item ->
                val tone = if (item.isUrgent) glass.warningColor else MaterialTheme.colorScheme.primary
                GlassCard(
                    padding = 14.dp,
                    onClick = { vm.selectTab(item.targetRoute) },
                    modifier = Modifier.animateItem()
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(tone.copy(alpha = 0.16f))
                                .border(1.dp, tone.copy(alpha = 0.25f), RoundedCornerShape(14.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (item.isUrgent) Icons.Rounded.PriorityHigh else Icons.Rounded.Schedule,
                                null,
                                tint = tone,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                item.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                item.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                            null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Recent Transactions
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("تراکنش‌های اخیر", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                TextButton(onClick = { vm.selectTab("accounting") }) { Text("مشاهده همه") }
            }
        }
        val recent = transactions.take(5)
        if (recent.isEmpty()) {
            item {
                AnimatedEntrance(delayMs = 150) {
                    GlassCard {
                        SectionStatusView(
                            icon = Icons.Rounded.AccountBalanceWallet,
                            title = "هنوز تراکنشی ثبت نشده است",
                            description = "پیامک‌های بانکی خود را از بخش حسابداری جای‌گذاری یا با لاکت به اشتراک بگذارید.",
                            actionLabel = "رفتن به حسابداری",
                            onAction = { vm.selectTab("accounting") }
                        )
                    }
                }
            }
        } else {
            items(recent, key = { it.id }) { tx ->
                val bank = IranianBanks.byId(tx.bankId)
                GlassCard(
                    padding = 14.dp,
                    onClick = { vm.selectTab("accounting") },
                    modifier = Modifier.animateItem()
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(bank.color.copy(alpha = 0.18f))
                                .border(1.dp, bank.color.copy(alpha = 0.28f), RoundedCornerShape(14.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(bank.shortNameFa.take(1), color = bank.color, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                tx.merchantOrCounterparty.ifBlank { bank.nameFa },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                JalaliCalendar.relativeDayLabel(tx.occurredAt) + " • " + JalaliCalendar.formatTime(tx.occurredAt),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        PrivacyAmountText(
                            rial = if (tx.direction == "OUT") -tx.amountRial else tx.amountRial,
                            hideAmounts = settings.hideAmounts,
                            showSign = true,
                            color = when (tx.direction) {
                                "IN" -> glass.depositColor
                                "OUT" -> glass.withdrawColor
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
            }
        }
    }

    if (showRoundingInfo) {
        AlertDialog(
            onDismissRequest = { showRoundingInfo = false },
            title = { Text("نحوه محاسبه و نمایش تومان") },
            text = { Text(Money.ROUNDING_EXPLANATION_FA) },
            confirmButton = { TextButton(onClick = { showRoundingInfo = false }) { Text("متوجه شدم") } }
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
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = LocketMotion.bouncySpring(),
        label = "quick_action_scale"
    )
    Column(
        modifier = modifier
            .scale(scale)
            .clip(RoundedCornerShape(20.dp))
            .background(glass.glassSurface)
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(listOf(tint.copy(alpha = 0.30f), glass.glassBorderSubtle)),
                shape = RoundedCornerShape(20.dp)
            )
            .clickable(interactionSource = interaction, indication = ripple(color = tint.copy(alpha = 0.25f)), onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(tint.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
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

/** Smooth cubic Bézier sparkline with luminous gradient area fill and animated draw-in sweep. */
@Composable
private fun BalanceSparklineChart(points: List<Float>, lineColor: Color, modifier: Modifier = Modifier) {
    val glass = LocalLocketGlass.current
    var played by remember(points) { mutableStateOf(false) }
    val sweep by animateFloatAsState(
        targetValue = if (played) 1f else 0f,
        animationSpec = tween(durationMillis = 750, easing = FastOutSlowInEasing),
        label = "sparkline_sweep"
    )
    LaunchedEffect(points) { played = true }

    Canvas(modifier = modifier) {
        if (points.size < 2) return@Canvas
        val minV = points.minOrNull() ?: 0f
        val maxV = points.maxOrNull() ?: 1f
        val range = (maxV - minV).coerceAtLeast(1f)
        val padY = 14f

        // Subtle horizontal guide lines
        for (i in 0..2) {
            val gy = padY + (size.height - padY * 2f) * (i / 2f)
            drawLine(
                color = glass.glassBorderSubtle,
                start = Offset(0f, gy),
                end = Offset(size.width, gy),
                strokeWidth = 1f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 10f))
            )
        }

        val coords = points.mapIndexed { idx, v ->
            val x = size.width * (idx.toFloat() / (points.size - 1))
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

        clipRect(right = size.width * sweep) {
            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(lineColor.copy(alpha = 0.28f), Color.Transparent)
                )
            )
            drawPath(
                path = strokePath,
                color = lineColor,
                style = Stroke(width = 5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }

        if (sweep > 0.96f) {
            val last = coords.last()
            drawCircle(color = lineColor.copy(alpha = 0.26f), radius = 14f, center = last)
            drawCircle(color = Color.White, radius = 7f, center = last)
            drawCircle(color = lineColor, radius = 5f, center = last)
        }
    }
}
