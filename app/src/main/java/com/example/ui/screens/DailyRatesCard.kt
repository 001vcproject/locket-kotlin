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
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoGraph
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
import com.example.modules.assets.MarketRatesRepository
import com.example.modules.assets.MarketRatesStatus
import com.example.modules.assets.PortfolioValuation
import com.example.modules.assets.TrackedAssetSpec
import com.example.ui.components.GlassCard
import com.example.ui.components.LocketBadgePill
import com.example.ui.components.LtrText
import com.example.ui.components.PrivacyAmountText
import com.example.ui.components.accessibleTint
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketMotion
import com.example.ui.theme.VazirmatnFamily
import kotlin.math.abs

/**
 * Editorial «نرخ روز» card for Home:
 * - Two featured hero cards for 18k gold and US dollar
 * - A calm hairline-grouped 2×2 matrix for coin & currency rates
 * - Honest update/stale/offline status with zero provider/source labels
 * - Public rates stay legible; personal holding total honours [hideAmounts].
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
            lastFetched == null -> "در انتظار دریافت نرخ"
            status.isOfflineOrError -> "آخرین نرخ: ${JalaliCalendar.relativeDayLabel(lastFetched)} • ${JalaliCalendar.formatTime(lastFetched)}"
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
                animation = tween(durationMillis = 850, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "rates_spin_angle"
        )
    } else null

    val featuredSpecs = remember { AssetCatalog.HOME_RATES.take(2) }
    val matrixRows = remember { AssetCatalog.HOME_RATES.drop(2).chunked(2) }

    GlassCard(
        elevated = true,
        accentTint = glass.amberText,
        padding = 16.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag("home_daily_rates_card")
    ) {
        // Header row: minimal emblem, title + honest freshness line, refresh trigger
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(glass.amberText.copy(alpha = if (glass.isDark) 0.16f else 0.11f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoGraph,
                    contentDescription = null,
                    tint = glass.amberText,
                    modifier = Modifier.size(19.dp)
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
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
                            (fadeIn(LocketMotion.smoothTween(160, animationsEnabled)) +
                                scaleIn(initialScale = 0.9f, animationSpec = LocketMotion.snappySpring(animationsEnabled))) togetherWith
                                (fadeOut(LocketMotion.exitTween(100, animationsEnabled)) +
                                    scaleOut(targetScale = 0.9f, animationSpec = LocketMotion.exitTween(100, animationsEnabled)))
                        },
                        label = "rates_status_badge"
                    ) { state ->
                        when (state) {
                            "offline" -> LocketBadgePill("آفلاین", glass.warningColor)
                            "stale" -> LocketBadgePill("قدیمی", glass.warningColor)
                            "live" -> Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(glass.depositColor)
                            )
                            else -> Unit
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
            Text(
                text = status.errorFa.orEmpty(),
                style = MaterialTheme.typography.labelSmall,
                color = glass.warningColor,
                modifier = Modifier.padding(top = 8.dp)
            )
        }

        Spacer(Modifier.height(14.dp))

        // 2-up featured hero rate cards (Gold 18k & USD)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            featuredSpecs.forEach { spec ->
                FeaturedRateCard(
                    spec = spec,
                    rate = rates[spec.key],
                    animationsEnabled = animationsEnabled,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Unified hairline-grouped matrix for remaining rates (no noisy nested boxes)
        if (matrixRows.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            val matrixShape = RoundedCornerShape(16.dp)
            val matrixBg = if (glass.isDark) {
                MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(matrixShape)
                    .background(matrixBg)
                    .border(0.75.dp, glass.glassBorderSubtle, matrixShape)
            ) {
                matrixRows.forEachIndexed { rowIdx, pair ->
                    if (rowIdx > 0) {
                        HorizontalDivider(color = glass.glassBorderSubtle, thickness = 0.75.dp)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        pair.forEachIndexed { colIdx, spec ->
                            if (colIdx > 0) {
                                VerticalDivider(
                                    color = glass.glassBorderSubtle,
                                    thickness = 0.75.dp,
                                    modifier = Modifier.fillMaxHeight().padding(vertical = 8.dp)
                                )
                            }
                            CompactMatrixRateCell(
                                spec = spec,
                                rate = rates[spec.key],
                                animationsEnabled = animationsEnabled,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = glass.glassBorderSubtle)
        Spacer(Modifier.height(4.dp))

        // Footer entry point to «سایر دارایی‌های من»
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
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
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
                imageVector = Icons.Rounded.KeyboardArrowLeft, // RTL forward chevron
                contentDescription = "مشاهده سایر دارایی‌ها",
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun FeaturedRateCard(
    spec: TrackedAssetSpec,
    rate: MarketRateEntity?,
    animationsEnabled: Boolean,
    modifier: Modifier = Modifier
) {
    val glass = LocalLocketGlass.current
    val accent = accessibleTint(spec.accentColor, glass.isDark)
    val shape = RoundedCornerShape(18.dp)
    val bgBrush = remember(accent, glass.isDark) {
        Brush.verticalGradient(
            listOf(
                accent.copy(alpha = if (glass.isDark) 0.16f else 0.10f),
                accent.copy(alpha = if (glass.isDark) 0.05f else 0.03f)
            )
        )
    }
    val itemStale = rate != null && MarketRatesRepository.isItemStale(rate)

    Column(
        modifier = modifier
            .clip(shape)
            .background(bgBrush)
            .border(0.85.dp, accent.copy(alpha = if (glass.isDark) 0.28f else 0.20f), shape)
            .padding(horizontal = 12.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = if (rate != null) {
                    "${spec.titleFa}: ${Money.formatTomanFromRial(rate.priceRial, hideAmounts = false)}"
                } else {
                    "${spec.titleFa}: نرخ در دسترس نیست"
                }
            },
        verticalArrangement = Arrangement.spacedBy(8.dp)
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
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.20f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = spec.symbolBadge,
                        color = accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
                Text(
                    text = spec.shortTitleFa,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            RateDeltaPill(rate = rate)
        }

        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            if (rate != null) {
                val tomanFormatted = remember(rate.priceRial) {
                    val toman = rate.priceRial / 10L
                    PersianFormat.formatInteger(toman)
                }
                AnimatedContent(
                    targetState = tomanFormatted,
                    transitionSpec = {
                        if (animationsEnabled) {
                            (slideInVertically(LocketMotion.smoothTween(220, true)) { it / 3 } +
                                fadeIn(LocketMotion.smoothTween(180, true))) togetherWith
                                (slideOutVertically(LocketMotion.exitTween(140, true)) { -it / 3 } +
                                    fadeOut(LocketMotion.exitTween(120, true)))
                        } else {
                            fadeIn(LocketMotion.smoothTween(0, false)) togetherWith fadeOut(LocketMotion.exitTween(0, false))
                        }
                    },
                    label = "hero_rate_value_${spec.key}"
                ) { value ->
                    LtrText(
                        text = value,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = VazirmatnFamily,
                            fontFeatureSettings = "tnum",
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = (-0.3).sp
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = if (itemStale) "تومان • قدیمی" else "تومان",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = if (itemStale) glass.warningColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            } else {
                Text(
                    text = "—",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "تومان",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun CompactMatrixRateCell(
    spec: TrackedAssetSpec,
    rate: MarketRateEntity?,
    animationsEnabled: Boolean,
    modifier: Modifier = Modifier
) {
    val glass = LocalLocketGlass.current
    val accent = accessibleTint(spec.accentColor, glass.isDark)
    val itemStale = rate != null && MarketRatesRepository.isItemStale(rate)

    Column(
        modifier = modifier
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = if (rate != null) {
                    "${spec.titleFa}: ${Money.formatTomanFromRial(rate.priceRial, hideAmounts = false)}"
                } else {
                    "${spec.titleFa}: نرخ در دسترس نیست"
                }
            },
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(accent)
                )
                Text(
                    text = spec.shortTitleFa,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            RateDeltaPill(rate = rate)
        }
        if (rate != null) {
            val formatted = remember(rate.priceRial) {
                PersianFormat.formatInteger(rate.priceRial / 10L)
            }
            AnimatedContent(
                targetState = formatted,
                transitionSpec = {
                    fadeIn(LocketMotion.smoothTween(160, animationsEnabled)) togetherWith
                        fadeOut(LocketMotion.exitTween(100, animationsEnabled))
                },
                label = "matrix_rate_value_${spec.key}"
            ) { value ->
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    LtrText(
                        text = value,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontFamily = VazirmatnFamily,
                            fontFeatureSettings = "tnum",
                            fontWeight = FontWeight.Bold
                        ),
                        color = if (itemStale) glass.warningColor else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "تومان",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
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

@Composable
private fun RateDeltaPill(rate: MarketRateEntity?) {
    val pct = rate?.changePercent ?: return
    if (abs(pct) < 0.01) return
    val glass = LocalLocketGlass.current
    val deltaColor = when (rate.changeDirection) {
        "UP" -> glass.depositColor
        "DOWN" -> glass.withdrawColor
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val arrow = when (rate.changeDirection) {
        "UP" -> "▲"
        "DOWN" -> "▼"
        else -> ""
    }
    val pctStr = PersianFormat.toPersianDigits(
        String.format(java.util.Locale.US, "%.1f", abs(pct))
    ).replace('.', '٫')
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(deltaColor.copy(alpha = if (glass.isDark) 0.16f else 0.12f))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        LtrText(
            text = "$arrow $pctStr٪",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = VazirmatnFamily,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold
            ),
            color = deltaColor,
            maxLines = 1
        )
    }
}

