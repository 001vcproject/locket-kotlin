package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.AutoGraph
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.data.MarketRateEntity
import com.example.core.util.JalaliCalendar
import com.example.core.util.Money
import com.example.core.util.PersianFormat
import com.example.modules.assets.AssetCatalog
import com.example.modules.assets.MarketRatesStatus
import com.example.modules.assets.PortfolioValuation
import com.example.modules.assets.TrackedAssetSpec
import com.example.ui.components.GlassCard
import com.example.ui.components.LocketBadgePill
import com.example.ui.components.LtrText
import com.example.ui.components.PrivacyAmountText
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketMotion
import com.example.ui.theme.VazirmatnFamily
import kotlin.math.abs

/**
 * Chic, modern «نرخ روز» card for Home displaying live TGJU gold, coin and
 * currency rates in integer Toman with honest update/stale/offline status.
 * Public market rates stay legible; personal holding totals respect [hideAmounts].
 */
@Composable
internal fun DailyRatesCard(
    rates: Map<String, MarketRateEntity>,
    status: MarketRatesStatus,
    otherAssetsValuation: PortfolioValuation?,
    hideAmounts: Boolean,
    onRefresh: () -> Unit,
    onOpenOtherAssets: () -> Unit,
    modifier: Modifier = Modifier
) {
    val glass = LocalLocketGlass.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val lastFetched = remember(rates, status.lastFetchedAt) {
        status.lastFetchedAt ?: rates.values.maxOfOrNull { it.fetchedAt }
    }
    val isStale = remember(lastFetched, status.isRefreshing) {
        lastFetched != null && status.copy(lastFetchedAt = lastFetched).isStale()
    }
    val hasRates = rates.isNotEmpty()
    val updatedText = remember(lastFetched, status.isOfflineOrError, isStale) {
        when {
            lastFetched == null -> "هنوز نرخی دریافت نشده است"
            status.isOfflineOrError -> "آخرین نرخ ذخیره‌شده: ${JalaliCalendar.relativeDayLabel(lastFetched)} • ${JalaliCalendar.formatTime(lastFetched)}"
            isStale -> "نرخ قدیمی: ${JalaliCalendar.relativeDayLabel(lastFetched)} • ${JalaliCalendar.formatTime(lastFetched)}"
            else -> "به‌روزرسانی ${JalaliCalendar.relativeDayLabel(lastFetched)} • ${JalaliCalendar.formatTime(lastFetched)}"
        }
    }

    val spinAngleState: androidx.compose.runtime.State<Float>? = if (status.isRefreshing && animationsEnabled) {
        val infinite = rememberInfiniteTransition(label = "rates_refresh_spin")
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "rates_spin_angle"
        )
    } else null

    GlassCard(
        elevated = true,
        accentTint = glass.amberText,
        padding = 16.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag("home_daily_rates_card")
    ) {
        // Header row: emblem + title + honest status + refresh trigger
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(glass.amberText.copy(alpha = if (glass.isDark) 0.18f else 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoGraph,
                    contentDescription = null,
                    tint = glass.amberText,
                    modifier = Modifier.size(20.dp)
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "نرخ روز",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                    val badgeState = when {
                        status.isOfflineOrError && hasRates -> "offline"
                        isStale -> "stale"
                        hasRates -> "live"
                        else -> "waiting"
                    }
                    AnimatedContent(
                        targetState = badgeState,
                        transitionSpec = {
                            (fadeIn(LocketMotion.smoothTween(180, animationsEnabled)) +
                                scaleIn(initialScale = 0.92f, animationSpec = LocketMotion.snappySpring(animationsEnabled))) togetherWith
                                (fadeOut(LocketMotion.exitTween(110, animationsEnabled)) +
                                    scaleOut(targetScale = 0.92f, animationSpec = LocketMotion.exitTween(110, animationsEnabled)))
                        },
                        label = "rates_status_badge"
                    ) { state ->
                        when (state) {
                            "offline" -> LocketBadgePill("آفلاین", glass.warningColor)
                            "stale" -> LocketBadgePill("قدیمی", glass.warningColor)
                            "live" -> LocketBadgePill("TGJU", glass.depositColor)
                            else -> LocketBadgePill("در انتظار", MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = if (status.isOfflineOrError) Icons.Rounded.CloudOff else Icons.Rounded.Schedule,
                        contentDescription = null,
                        tint = if (status.isOfflineOrError || isStale) glass.warningColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = updatedText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (status.isOfflineOrError || isStale) glass.warningColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            IconButton(
                onClick = onRefresh,
                enabled = !status.isRefreshing,
                modifier = Modifier.testTag("refresh_daily_rates")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "به‌روزرسانی نرخ روز",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.graphicsLayer {
                        rotationZ = spinAngleState?.value ?: 0f
                    }
                )
            }
        }

        AnimatedVisibility(
            visible = status.isOfflineOrError && !hasRates && !status.errorFa.isNullOrBlank(),
            enter = expandVertically(LocketMotion.fluidSpring(animationsEnabled)) + fadeIn(LocketMotion.smoothTween(180, animationsEnabled)),
            exit = shrinkVertically(LocketMotion.exitTween(140, animationsEnabled)) + fadeOut(LocketMotion.exitTween(110, animationsEnabled))
        ) {
            Column {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = status.errorFa.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = glass.warningColor
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // 2-column premium metallic rate tiles
        val rows = remember { AssetCatalog.HOME_RATES.chunked(2) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            rows.forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    pair.forEach { spec ->
                        DailyRateTile(
                            spec = spec,
                            rate = rates[spec.key],
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = glass.glassBorderSubtle)
        Spacer(Modifier.height(4.dp))

        // Footer jump link into «سایر دارایی‌ها» with optional masked portfolio total
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(14.dp))
                .clickable(role = Role.Button, onClick = onOpenOtherAssets)
                .padding(horizontal = 6.dp, vertical = 6.dp)
                .testTag("daily_rates_open_assets"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "سایر دارایی‌های من",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (otherAssetsValuation != null && (otherAssetsValuation.valuedCount > 0 || otherAssetsValuation.unpricedCount > 0)) {
                    if (otherAssetsValuation.valuedCount > 0) {
                        PrivacyAmountText(
                            rial = otherAssetsValuation.totalRial,
                            hideAmounts = hideAmounts,
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    } else {
                        Text(
                            text = "نرخ در دسترس نیست",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Text(
                        text = "طلا، سکه و ارز خود را ثبت کنید",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                contentDescription = "مشاهده سایر دارایی‌ها",
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun DailyRateTile(
    spec: TrackedAssetSpec,
    rate: MarketRateEntity?,
    modifier: Modifier = Modifier
) {
    val glass = LocalLocketGlass.current
    val shape = RoundedCornerShape(16.dp)
    val bgTint = if (glass.isDark) {
        MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val itemStale = rate != null && com.example.modules.assets.MarketRatesRepository.isItemStale(rate)
    val deltaColor = when (rate?.changeDirection) {
        "UP" -> glass.depositColor
        "DOWN" -> glass.withdrawColor
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Column(
        modifier = modifier
            .clip(shape)
            .background(bgTint)
            .border(
                width = 0.75.dp,
                color = glass.glassBorderSubtle,
                shape = shape
            )
            .padding(horizontal = 11.dp, vertical = 10.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = if (rate != null) {
                    "${spec.titleFa}: ${Money.formatTomanFromRial(rate.priceRial, hideAmounts = false)}"
                } else {
                    "${spec.titleFa}: نرخ در دسترس نیست"
                }
            },
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(spec.accentColor.copy(alpha = 0.20f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = spec.symbolBadge,
                        color = if (glass.isDark) lerp(spec.accentColor, Color.White, 0.35f) else lerp(spec.accentColor, Color.Black, 0.25f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
                Text(
                    text = spec.shortTitleFa,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            val pct = rate?.changePercent
            if (pct != null && abs(pct) >= 0.01) {
                val arrow = if (rate.changeDirection == "UP") "▲" else if (rate.changeDirection == "DOWN") "▼" else ""
                val pctStr = PersianFormat.toPersianDigits(String.format(java.util.Locale.US, "%.1f", abs(pct))).replace('.', '٫')
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(deltaColor.copy(alpha = 0.14f))
                        .padding(horizontal = 5.dp, vertical = 2.dp)
                ) {
                    LtrText(
                        text = "$arrow $pctStr٪",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = VazirmatnFamily,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = deltaColor
                    )
                }
            }
        }
        if (rate != null) {
            PrivacyAmountText(
                rial = rate.priceRial,
                hideAmounts = false,
                animateChanges = false,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = FontWeight.Bold
                )
            )
            val sourceLabel = rate.sourceTimeText.takeIf { it.isNotBlank() }?.let { PersianFormat.toPersianDigits(it) }
            if (sourceLabel != null || itemStale) {
                Text(
                    text = buildString {
                        if (itemStale) append("قدیمی")
                        if (itemStale && sourceLabel != null) append(" • ")
                        if (sourceLabel != null) append("منبع: ").append(sourceLabel)
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = if (itemStale) glass.warningColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        } else {
            Text(
                text = "—",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
