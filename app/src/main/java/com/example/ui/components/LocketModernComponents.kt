package com.example.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.core.util.PersianFormat
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketMotion

/** Shared modern dialog shape across Locket. */
val LocketDialogShape: Shape = RoundedCornerShape(28.dp)

/** Crisp rounded-square icon container with soft gradient wash and subtle tinted border. */
@Composable
fun LocketIconTile(
    icon: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 42.dp,
    iconSize: Dp = 20.dp,
    cornerRadius: Dp = 14.dp,
    contentDescription: String? = null
) {
    val glass = LocalLocketGlass.current
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        tint.copy(alpha = if (glass.isDark) 0.24f else 0.16f),
                        tint.copy(alpha = if (glass.isDark) 0.12f else 0.08f)
                    )
                )
            )
            .border(1.dp, tint.copy(alpha = if (glass.isDark) 0.34f else 0.22f), shape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(iconSize)
        )
    }
}

/** Monogram badge (e.g. bank initial) with subtle tinted gradient and crisp hairline rim. */
@Composable
fun LocketMonogramTile(
    letter: String,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 42.dp,
    cornerRadius: Dp = 14.dp
) {
    val glass = LocalLocketGlass.current
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        tint.copy(alpha = if (glass.isDark) 0.26f else 0.16f),
                        tint.copy(alpha = if (glass.isDark) 0.13f else 0.08f)
                    )
                )
            )
            .border(1.dp, tint.copy(alpha = if (glass.isDark) 0.36f else 0.24f), shape),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = letter.take(1).ifBlank { "•" },
            color = tint,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
    }
}

/** Compact semantic status pill used in headers, listings, and cards. */
@Composable
fun LocketBadgePill(
    text: String,
    tint: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null
) {
    val glass = LocalLocketGlass.current
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(tint.copy(alpha = if (glass.isDark) 0.18f else 0.11f))
            .border(0.75.dp, tint.copy(alpha = if (glass.isDark) 0.34f else 0.22f), RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(12.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Clean unified top screen header with optional subtitle/count badge and trailing action controls. */
@Composable
fun LocketHeaderBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable RowScope.() -> Unit)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (leadingContent != null) {
                leadingContent()
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        if (trailingContent != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                content = trailingContent
            )
        }
    }
}

/** Section header row with optional count badge and trailing action link. */
@Composable
fun LocketSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    count: Int? = null,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 0.dp, top = 4.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(16.dp)
                    .clip(CircleShape)
                    .background(accentColor)
            )
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (count != null && count > 0) {
                LocketBadgePill(text = PersianFormat.formatInt(count), tint = accentColor)
            }
        }
        if (actionLabel != null && onAction != null) {
            TextButton(
                onClick = onAction,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(actionLabel, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/**
 * Modern grouped glass container for sleek multi-row listings (iOS/M3 Settings & Feed aesthetic).
 * Replaces noisy stacks of separate bordered cards with a cohesive rounded surface and inset dividers.
 */
@Composable
fun GroupedListCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    elevated: Boolean = false,
    accentTint: Color? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val glass = LocalLocketGlass.current
    val bgTop = when {
        accentTint != null -> accentTint.copy(alpha = if (glass.isDark) 0.14f else 0.08f)
        elevated -> glass.glassElevated
        else -> glass.glassSurface
    }
    val bgBottom = when {
        accentTint != null -> if (glass.isDark) Color(0x10FFFFFF) else glass.glassElevated
        elevated -> glass.glassSurface
        else -> glass.glassSurface.copy(alpha = glass.glassSurface.alpha * 0.78f)
    }
    val borderBrush = Brush.verticalGradient(
        listOf(
            when {
                accentTint != null -> accentTint.copy(alpha = if (glass.isDark) 0.36f else 0.24f)
                elevated -> glass.specularHighlight
                else -> glass.glassBorder
            },
            glass.glassBorderSubtle
        )
    )
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .clip(shape)
                .background(Brush.verticalGradient(listOf(bgTop, bgBottom)))
                .border(1.dp, borderBrush, shape),
            content = content
        )
    }
}

/** Position of a row inside a virtualized grouped glass list (for seamless rounded ends in LazyColumn). */
enum class GroupedRowPosition {
    SINGLE, FIRST, MIDDLE, LAST;

    companion object {
        fun forIndex(index: Int, size: Int): GroupedRowPosition = when {
            size <= 1 -> SINGLE
            index == 0 -> FIRST
            index == size - 1 -> LAST
            else -> MIDDLE
        }
    }
}

/**
 * Virtualized single row container styled to merge seamlessly with adjacent rows
 * in a LazyColumn, so large days/lists never compose all rows at once.
 */
@Composable
fun GroupedListRowCard(
    position: GroupedRowPosition,
    modifier: Modifier = Modifier,
    showDivider: Boolean = position == GroupedRowPosition.FIRST || position == GroupedRowPosition.MIDDLE,
    dividerInsetStart: Dp = 68.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val glass = LocalLocketGlass.current
    val shape = remember(position) {
        when (position) {
            GroupedRowPosition.SINGLE -> RoundedCornerShape(22.dp)
            GroupedRowPosition.FIRST -> RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 0.dp, bottomEnd = 0.dp)
            GroupedRowPosition.MIDDLE -> RoundedCornerShape(0.dp)
            GroupedRowPosition.LAST -> RoundedCornerShape(topStart = 0.dp, topEnd = 0.dp, bottomStart = 22.dp, bottomEnd = 22.dp)
        }
    }
    val bgColor = glass.glassSurface
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .clip(shape)
                .background(bgColor)
                .then(
                    if (position == GroupedRowPosition.SINGLE) {
                        Modifier.border(1.dp, glass.glassBorder, shape)
                    } else {
                        Modifier
                    }
                )
        ) {
            content()
            if (showDivider) LocketListDivider(insetStart = dividerInsetStart)
        }
    }
}

/** Crisp inset divider aligned inside [GroupedListCard]. */
@Composable
fun LocketListDivider(insetStart: Dp = 68.dp) {
    val glass = LocalLocketGlass.current
    HorizontalDivider(
        modifier = Modifier.padding(start = insetStart, end = 16.dp),
        thickness = 0.75.dp,
        color = glass.glassBorderSubtle
    )
}

/**
 * Polished interactive row inside [GroupedListCard] with subtle physical press feedback,
 * >= 60.dp touch height, leading icon/monogram slot, title + optional badge pill, subtitle, and trailing slot / chevron.
 */
@Composable
fun LocketListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    badgeText: String? = null,
    badgeTint: Color = MaterialTheme.colorScheme.primary,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    showChevron: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    val rowModifier = if (onClick != null) {
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val pressBgAlpha by animateFloatAsState(
            targetValue = if (pressed) 0.06f else 0f,
            animationSpec = LocketMotion.pressSpring(animationsEnabled),
            label = "list_row_press_bg"
        )
        modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = pressBgAlpha))
            .clickable(
                indication = ripple(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                interactionSource = interaction,
                onClick = onClick
            )
            .padding(horizontal = 14.dp, vertical = 10.dp)
    } else {
        modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    }

    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (leading != null) {
            leading()
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = title,
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (!badgeText.isNullOrBlank()) {
                    LocketBadgePill(text = badgeText, tint = badgeTint)
                }
            }
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (trailing != null) {
            trailing()
        }
        if (showChevron) {
            Icon(
                // H-11: in forced RTL the forward chevron points left; an
                // AutoMirrored icon would flip it to point right (backwards).
                imageVector = Icons.Rounded.KeyboardArrowLeft,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/** Animated dual-tone comparison bar (e.g. Income vs Expense ratio). */
@Composable
fun LocketRatioBar(
    primaryValue: Long,
    secondaryValue: Long,
    primaryColor: Color,
    secondaryColor: Color,
    modifier: Modifier = Modifier,
    height: Dp = 7.dp,
    trackColor: Color = Color.White.copy(alpha = 0.14f)
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    val total = (primaryValue.coerceAtLeast(0L) + secondaryValue.coerceAtLeast(0L)).toFloat()
    val targetRatio = if (total > 0f) (primaryValue.coerceAtLeast(0L).toFloat() / total).coerceIn(0f, 1f) else 0.5f
    val animRatio by animateFloatAsState(
        targetValue = targetRatio,
        animationSpec = LocketMotion.fluidSpring(animationsEnabled),
        label = "ratio_bar_anim"
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(trackColor),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        if (total <= 0f) {
            Spacer(Modifier.fillMaxSize())
        } else {
            if (animRatio > 0.01f) {
                Box(
                    modifier = Modifier
                        .weight(animRatio)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(primaryColor)
                )
            }
            if ((1f - animRatio) > 0.01f) {
                Box(
                    modifier = Modifier
                        .weight(1f - animRatio)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(secondaryColor)
                )
            }
        }
    }
}
