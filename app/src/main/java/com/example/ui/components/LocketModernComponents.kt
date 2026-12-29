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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.core.util.PersianFormat
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketMotion

/**
 * Darkens (light theme) or lightens (dark theme) a decorative tint until it
 * reaches WCAG AA 4.5:1 against the surface it sits on. Bank/asset brand
 * colours (gold, cyan, mint...) are far too light to read as badge,
 * monogram or icon text on white, and too dark on the obsidian canvas.
 * The tinted fill behind the text only lowers contrast further, so the
 * target is checked against the plain surface with headroom.
 */
internal fun accessibleTint(tint: Color, isDark: Boolean): Color {
    val surface = if (isDark) Color(0xFF131822) else Color.White
    val target = if (isDark) Color.White else Color.Black
    var result = tint.copy(alpha = 1f)
    var step = 0f
    while (contrastRatio(result, surface) < 4.6f && step < 1f) {
        step += 0.05f
        result = lerp(tint.copy(alpha = 1f), target, step)
    }
    return result
}

internal fun contrastRatio(a: Color, b: Color): Float {
    val la = a.luminance(); val lb = b.luminance()
    val hi = maxOf(la, lb); val lo = minOf(la, lb)
    return (hi + 0.05f) / (lo + 0.05f)
}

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
            .background(tint.copy(alpha = if (glass.isDark) 0.16f else 0.11f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = accessibleTint(tint, glass.isDark),
            modifier = Modifier.size(iconSize)
        )
    }
}

/** Monogram badge (e.g. bank initial) with calm flat tonal fill. */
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
            .background(tint.copy(alpha = if (glass.isDark) 0.18f else 0.11f)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = letter.take(1).ifBlank { "•" },
            color = accessibleTint(tint, glass.isDark),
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
        val fg = accessibleTint(tint, glass.isDark)
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(12.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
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
                    modifier = Modifier.semantics { heading() },
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    val animationsEnabled = LocalAnimationsEnabled.current
                    androidx.compose.animation.AnimatedContent(
                        targetState = subtitle,
                        transitionSpec = {
                            androidx.compose.animation.fadeIn(LocketMotion.smoothTween(160, animationsEnabled))
                                .let { enter ->
                                    androidx.compose.animation.ContentTransform(
                                        targetContentEnter = enter,
                                        initialContentExit = androidx.compose.animation.fadeOut(LocketMotion.exitTween(100, animationsEnabled))
                                    )
                                }
                        },
                        label = "header_subtitle"
                    ) { text ->
                        Text(
                            text = text,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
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
                modifier = Modifier.semantics { heading() },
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
    val bg = when {
        accentTint != null && glass.isDark -> androidx.compose.ui.graphics.lerp(glass.glassSurface, accentTint, 0.10f)
        accentTint != null -> androidx.compose.ui.graphics.lerp(glass.glassElevated, accentTint, 0.04f)
        elevated -> glass.glassElevated
        else -> glass.glassSurface
    }
    val borderColor = when {
        accentTint != null -> accentTint.copy(alpha = if (glass.isDark) 0.28f else 0.18f)
        elevated -> glass.glassBorder
        else -> glass.glassBorderSubtle
    }
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .clip(shape)
                .background(bg)
                .border(0.75.dp, borderColor, shape),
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
                .border(0.75.dp, glass.glassBorderSubtle, shape)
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
    val onSurfaceColor = MaterialTheme.colorScheme.onSurface
    val rowModifier = if (onClick != null) {
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val pressBgAlphaState = animateFloatAsState(
            targetValue = if (pressed) 0.06f else 0f,
            animationSpec = LocketMotion.pressSpring(animationsEnabled),
            label = "list_row_press_bg"
        )
        modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .drawBehind {
                val a = pressBgAlphaState.value
                if (a > 0f) drawRect(onSurfaceColor.copy(alpha = a))
            }
            .clickable(
                indication = ripple(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                interactionSource = interaction,
                role = Role.Button,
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
    trackColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f)
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    val total = (primaryValue.coerceAtLeast(0L) + secondaryValue.coerceAtLeast(0L)).toFloat()
    val targetRatio = if (total > 0f) (primaryValue.coerceAtLeast(0L).toFloat() / total).coerceIn(0f, 1f) else 0.5f
    val animRatioState = animateFloatAsState(
        targetValue = targetRatio,
        animationSpec = LocketMotion.fluidSpring(animationsEnabled),
        label = "ratio_bar_anim"
    )
    val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    Spacer(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .drawBehind {
                drawRect(trackColor)
                if (total <= 0f) return@drawBehind
                val gap = 2.dp.toPx()
                val r = animRatioState.value.coerceIn(0f, 1f)
                val radius = CornerRadius(size.height / 2f, size.height / 2f)
                val avail = (size.width - gap).coerceAtLeast(0f)
                val primaryW = avail * r
                val secondaryW = avail * (1f - r)
                if (isRtl) {
                    if (primaryW > 1f) {
                        drawRoundRect(
                            color = primaryColor,
                            topLeft = Offset(size.width - primaryW, 0f),
                            size = Size(primaryW, size.height),
                            cornerRadius = radius
                        )
                    }
                    if (secondaryW > 1f) {
                        drawRoundRect(
                            color = secondaryColor,
                            topLeft = Offset.Zero,
                            size = Size(secondaryW, size.height),
                            cornerRadius = radius
                        )
                    }
                } else {
                    if (primaryW > 1f) {
                        drawRoundRect(
                            color = primaryColor,
                            topLeft = Offset.Zero,
                            size = Size(primaryW, size.height),
                            cornerRadius = radius
                        )
                    }
                    if (secondaryW > 1f) {
                        drawRoundRect(
                            color = secondaryColor,
                            topLeft = Offset(primaryW + gap, 0f),
                            size = Size(secondaryW, size.height),
                            cornerRadius = radius
                        )
                    }
                }
            }
    )
}

/**
 * Compact dropdown filter trigger replacing persistent wrapping FilterChip walls
 * for secondary filters (direction, archive/trash, status). Keeps >= 48.dp touch target.
 */
@Composable
fun FilterMenuButton(
    label: String,
    options: List<Pair<String, String>>,
    selectedId: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    isActiveFilter: Boolean = false,
    leadingIcon: ImageVector? = null,
    testTag: String? = null
) {
    val glass = LocalLocketGlass.current
    val animationsEnabled = LocalAnimationsEnabled.current
    var expanded by remember { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 90f else -90f,
        animationSpec = LocketMotion.snappySpring(animationsEnabled),
        label = "filter_menu_chevron"
    )
    val tint = if (isActiveFilter) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    val bg = if (isActiveFilter) {
        MaterialTheme.colorScheme.primary.copy(alpha = if (glass.isDark) 0.16f else 0.10f)
    } else {
        glass.glassSurface
    }
    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(bg)
                .border(
                    width = 0.75.dp,
                    color = if (isActiveFilter) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f) else glass.glassBorderSubtle,
                    shape = RoundedCornerShape(14.dp)
                )
                .clickable(role = Role.Button) { expanded = true }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (leadingIcon != null) {
                Icon(leadingIcon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (isActiveFilter) FontWeight.Bold else FontWeight.Medium,
                color = if (isActiveFilter) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowLeft,
                contentDescription = "انتخاب فیلتر",
                tint = tint,
                modifier = Modifier
                    .size(16.dp)
                    .graphicsLayer { rotationZ = chevronRotation }
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { (id, text) ->
                val selected = id == selectedId
                DropdownMenuItem(
                    text = {
                        Text(
                            text = text,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelect(id)
                    }
                )
            }
        }
    }
}

/**
 * Open, borderless empty state suited for financial ledgers (Home & Accounting).
 * Uses clean horizontal alignment + subtle hairline instead of a giant bordered box.
 */
@Composable
fun InlineLedgerEmptyState(
    icon: ImageVector,
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val glass = LocalLocketGlass.current
    Column(modifier = modifier.fillMaxWidth()) {
        HorizontalDivider(color = glass.glassBorderSubtle)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 20.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = if (glass.isDark) 0.08f else 0.05f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (actionLabel != null && onAction != null) {
                    TextButton(
                        onClick = onAction,
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            text = actionLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

/**
 * Calm editorial empty state for content workspaces (Notebook notes, reminders, debts).
 * Typographic and airy with zero enclosing card border.
 */
@Composable
fun EditorialEmptyState(
    icon: ImageVector,
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val glass = LocalLocketGlass.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        HorizontalDivider(
            modifier = Modifier.width(40.dp).padding(bottom = 8.dp),
            thickness = 2.dp,
            color = glass.glassBorder
        )
        Icon(
            imageVector = icon,
            contentDescription = title,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
            modifier = Modifier.size(26.dp)
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        if (actionLabel != null && onAction != null) {
            TextButton(
                onClick = onAction,
                modifier = Modifier.padding(top = 4.dp).heightIn(min = 48.dp)
            ) {
                Text(actionLabel, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/**
 * Minimal security-framed empty state for Vault and sender verification screens.
 * No card border — uses a crisp tonal badge + direct privacy reassurance.
 */
@Composable
fun SecurityEmptyState(
    icon: ImageVector,
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    accentTint: Color = MaterialTheme.colorScheme.primary,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    val glass = LocalLocketGlass.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(accentTint.copy(alpha = if (glass.isDark) 0.14f else 0.09f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = accentTint,
                modifier = Modifier.size(24.dp)
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        if (actionLabel != null && onAction != null) {
            FilledTonalButton(
                onClick = onAction,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.padding(top = 4.dp).heightIn(min = 48.dp)
            ) {
                Text(actionLabel)
            }
        }
    }
}

