package com.example.ui.components

import android.app.Activity
import android.os.Build
import android.provider.Settings
import android.view.Window
import android.view.WindowManager
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.BuildConfig
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.core.util.Money
import com.example.core.util.PersianFormat
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketMotion

/**
 * Full-screen ambient tri-stop canvas with gently breathing, drifting aurora orbs
 * inspired by iOS 27 spatial liquid depth.
 */
@Composable
private fun rememberAnimationsEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        }.getOrDefault(true)
    }
}

@Composable
fun LocketAmbientBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val glass = LocalLocketGlass.current
    val animationsEnabled = rememberAnimationsEnabled()
    // M-12: keep the animation *states* and read their values only inside
    // the Canvas draw lambda below. Delegating (`val a by ...`) read them
    // in composition, recomposing the whole background — and its content —
    // on every frame. Now only the canvas redraws; the visual result is
    // identical.
    val driftAState: State<Float>
    val driftBState: State<Float>
    if (animationsEnabled) {
        val infinite = rememberInfiniteTransition(label = "ambient_aurora")
        driftAState = infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 16_000, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "orb_drift_a"
        )
        driftBState = infinite.animateFloat(
            initialValue = 1f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 20_000, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "orb_drift_b"
        )
    } else {
        driftAState = remember { mutableFloatStateOf(0.25f) }
        driftBState = remember { mutableFloatStateOf(0.75f) }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(glass.canvasTop, glass.canvasMid, glass.canvasBottom)
                )
            )
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            // Draw-phase reads (M-12): invalidates drawing, not composition.
            val driftA = driftAState.value
            val driftB = driftBState.value
            val c1 = Offset(
                x = size.width * (0.76f + 0.14f * driftA),
                y = size.height * (0.08f + 0.08f * driftB)
            )
            val r1 = size.maxDimension * (0.48f + 0.05f * driftA)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(glass.orbPrimary, Color.Transparent),
                    center = c1,
                    radius = r1
                ),
                radius = r1,
                center = c1
            )

            val c2 = Offset(
                x = size.width * (0.10f + 0.12f * driftB),
                y = size.height * (0.64f + 0.10f * driftA)
            )
            val r2 = size.maxDimension * (0.44f + 0.04f * driftB)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(glass.orbSecondary, Color.Transparent),
                    center = c2,
                    radius = r2
                ),
                radius = r2,
                center = c2
            )

            val c3 = Offset(
                x = size.width * (0.88f - 0.10f * driftA),
                y = size.height * (0.82f - 0.06f * driftB)
            )
            val r3 = size.maxDimension * 0.36f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(glass.orbTertiary, Color.Transparent),
                    center = c3,
                    radius = r3
                ),
                radius = r3,
                center = c3
            )
        }
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            content()
        }
    }
}

/** Layered frosted liquid-glass card with inner top-sheen wash, crisp specular rim, and press bounce (zero muddy elevation bleed). */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    elevated: Boolean = false,
    padding: Dp = 16.dp,
    accentTint: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val glass = LocalLocketGlass.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && onClick != null) 0.972f else 1f,
        animationSpec = LocketMotion.bouncySpring(),
        label = "glass_press_scale"
    )
    val bgTop = when {
        accentTint != null -> accentTint.copy(alpha = if (glass.isDark) 0.16f else 0.09f)
        elevated -> glass.glassElevated
        else -> glass.glassSurface
    }
    val bgBottom = when {
        accentTint != null -> if (glass.isDark) Color(0x12FFFFFF) else glass.glassElevated
        elevated -> glass.glassSurface
        else -> glass.glassSurface.copy(alpha = glass.glassSurface.alpha * 0.72f)
    }
    val borderBrush = Brush.verticalGradient(
        listOf(
            when {
                accentTint != null -> accentTint.copy(alpha = if (glass.isDark) 0.40f else 0.28f)
                elevated -> glass.specularHighlight
                else -> glass.glassBorder
            },
            glass.glassBorder.copy(alpha = if (glass.isDark) 0.12f else 0.08f),
            glass.glassBorderSubtle
        )
    )
    val clickModifier = if (onClick != null) {
        Modifier.clickable(
            interactionSource = interactionSource,
            indication = ripple(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)),
            onClick = onClick
        )
    } else Modifier

    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Column(
            modifier = modifier
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(shape)
                .background(Brush.verticalGradient(listOf(bgTop, bgBottom)))
                .border(width = 1.dp, brush = borderBrush, shape = shape)
                .then(clickModifier)
                .padding(padding),
            content = content
        )
    }
}

/** Smooth non-collapsing reveal animation (zero blank frame or layout jump). */
@Composable
fun AnimatedEntrance(
    delayMs: Int = 0,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (delayMs > 0) kotlinx.coroutines.delay(delayMs.toLong())
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing)
        )
    }
    Box(
        modifier = modifier.graphicsLayer {
            val p = progress.value
            alpha = (0.18f + 0.82f * p).coerceIn(0f, 1f)
            translationY = (1f - p) * 22f
            val s = 0.985f + 0.015f * p
            scaleX = s
            scaleY = s
        }
    ) {
        content()
    }
}

/** High-contrast sapphire gradient primary CTA pill with bouncy press feel. */
@Composable
fun LocketPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !busy) 0.968f else 1f,
        animationSpec = LocketMotion.bouncySpring(),
        label = "primary_cta_scale"
    )
    val shape = RoundedCornerShape(18.dp)
    val bgBrush = if (enabled) {
        Brush.horizontalGradient(
            listOf(Color(0xFF2563EB), Color(0xFF1D4ED8))
        )
    } else {
        Brush.horizontalGradient(
            listOf(
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f),
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
            )
        )
    }
    val glowColor = if (enabled) Color(0xFF3B82F6).copy(alpha = 0.28f) else Color.Transparent

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .drawBehind {
                if (enabled) {
                    drawRoundRect(
                        color = glowColor,
                        topLeft = Offset(6f, 10f),
                        size = androidx.compose.ui.geometry.Size(size.width - 12f, size.height),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(20.dp.toPx(), 20.dp.toPx())
                    )
                }
            }
            .clip(shape)
            .background(bgBrush)
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = if (enabled) 0.34f else 0.08f),
                        Color.White.copy(alpha = if (enabled) 0.06f else 0.02f)
                    )
                ),
                shape = shape
            )
            .clickable(
                enabled = enabled && !busy,
                interactionSource = interaction,
                indication = ripple(color = Color.White.copy(alpha = 0.28f)),
                onClick = onClick
            )
            .padding(horizontal = 20.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                color = Color.White,
                strokeWidth = 2.4.dp
            )
        } else {
            Text(
                text = text,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = if (enabled) Color.White else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.42f)
            )
        }
    }
}

/**
 * M-06: full-screen editor surface replacing large AlertDialogs for the
 * note/reminder/debt/vault/SMS-import editors. Same slot shape as
 * AlertDialog (title / text / confirm / dismiss) so call sites only change
 * the function name, but the editor gets the whole screen: fields are not
 * squeezed into a dialog at fontScale 1.5 or on a 360dp-wide phone, and
 * the actions stay pinned below the scrolling content.
 */
@Composable
fun LocketFullScreenEditor(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground
        ) {
            LocketAmbientBackground {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(modifier = Modifier.weight(1f)) { title() }
                        IconButton(onClick = onDismissRequest) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = "بستن ویرایشگر"
                            )
                        }
                    }
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) { text() }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(
                            8.dp, Alignment.End
                        ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        dismissButton?.invoke()
                        confirmButton()
                    }
                }
            }
        }
    }
}

/** Clean frosted colors for OutlinedTextField matching Locket's glass system. */
@Composable
fun locketTextFieldColors(): TextFieldColors {
    val glass = LocalLocketGlass.current
    return OutlinedTextFieldDefaults.colors(
        focusedContainerColor = if (glass.isDark) Color(0x1CFFFFFF) else Color.White,
        unfocusedContainerColor = if (glass.isDark) Color(0x10FFFFFF) else Color(0xCCFFFFFF),
        focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
        unfocusedBorderColor = glass.glassBorder,
        cursorColor = MaterialTheme.colorScheme.primary,
        focusedLabelColor = MaterialTheme.colorScheme.primary,
        unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** Sleek glass search pill replacing harsh default Material outlined search fields. */
@Composable
fun GlassSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    val glass = LocalLocketGlass.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(glass.glassSurface)
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(listOf(glass.glassBorder, glass.glassBorderSubtle)),
                shape = RoundedCornerShape(20.dp)
            )
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            Icons.Rounded.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth()
            )
        }
        AnimatedVisibility(
            visible = query.isNotEmpty(),
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut()
        ) {
            IconButton(onClick = { onQueryChange("") }) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = "پاک کردن جستجو",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

/** Smooth iOS-style sliding liquid segmented control replacing raw FilterChip rows. */
@Composable
fun LiquidSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    if (options.isEmpty()) return
    val glass = LocalLocketGlass.current
    val safeIndex = selectedIndex.coerceIn(0, options.lastIndex)
    // M-11: height grows with the system font scale instead of clipping
    // labels at fontScale 1.5 (the sliding thumb needs a definite height,
    // so this is a scaled height rather than a bare heightIn).
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
    val controlHeight = (48f * fontScale.coerceIn(1f, 1.6f)).dp

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(controlHeight)
            .clip(RoundedCornerShape(24.dp))
            .background(if (glass.isDark) Color(0x18FFFFFF) else Color(0xE6E4ECF7))
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(listOf(glass.glassBorder, glass.glassBorderSubtle)),
                shape = RoundedCornerShape(24.dp)
            )
            .padding(4.dp)
    ) {
        val segmentWidth = maxWidth / options.size
        val thumbOffset by animateDpAsState(
            targetValue = segmentWidth * safeIndex,
            animationSpec = LocketMotion.pillSlideSpring(),
            label = "segmented_thumb_offset"
        )

        // Sliding luminous glass thumb (zero shadow bleed, automatically mirrors in RTL)
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .width(segmentWidth)
                .fillMaxHeight()
                .clip(RoundedCornerShape(20.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.96f),
                            MaterialTheme.colorScheme.primary.copy(alpha = if (glass.isDark) 0.80f else 0.84f)
                        )
                    )
                )
                .border(
                    width = 1.dp,
                    brush = Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.35f), Color.White.copy(alpha = 0.08f))
                    ),
                    shape = RoundedCornerShape(20.dp)
                )
        )

        Row(modifier = Modifier.fillMaxSize()) {
            options.forEachIndexed { idx, label ->
                val isSelected = idx == safeIndex
                val textColor by animateColorAsState(
                    // M-10: onPrimary, not hard-coded white (dark primary
                    // is now light; white on it was 2.54:1).
                    targetValue = if (isSelected) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    animationSpec = LocketMotion.snappySpring(),
                    label = "segmented_text_color"
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(20.dp))
                        .semantics {
                            selected = isSelected
                            role = Role.Tab
                        }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onSelect(idx) }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        color = textColor,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        // M-11: wrap instead of clipping at large font scales.
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }
}

/** Displays integer Toman from exact Rial or fixed dots with smooth rolling crossfade. */
@Composable
fun PrivacyAmountText(
    rial: Long,
    hideAmounts: Boolean,
    modifier: Modifier = Modifier,
    showUnit: Boolean = true,
    showSign: Boolean = false,
    color: Color = MaterialTheme.colorScheme.onSurface,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.titleMedium
) {
    val text = Money.formatTomanFromRial(
        rial = rial,
        hideAmounts = hideAmounts,
        showUnit = showUnit,
        showSign = showSign
    )
    AnimatedContent(
        targetState = text,
        transitionSpec = {
            (fadeIn(tween(180)) + slideInVertically { it / 4 }) togetherWith
                (fadeOut(tween(140)) + slideOutVertically { -it / 4 })
        },
        modifier = modifier,
        label = "privacy_amount_crossfade"
    ) { display ->
        Text(
            text = display,
            color = color,
            style = style,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Reusable state view for loading, empty, and error states with honest Persian copy and retry. */
@Composable
fun SectionStatusView(
    icon: ImageVector,
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    isLoading: Boolean = false,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.size(36.dp),
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 3.dp
            )
        } else {
            val tone = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(listOf(tone.copy(alpha = 0.24f), tone.copy(alpha = 0.08f)))
                    )
                    .border(1.dp, tone.copy(alpha = 0.28f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = tone,
                    modifier = Modifier.size(30.dp)
                )
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (actionLabel != null && onAction != null) {
            FilledTonalButton(
                onClick = onAction,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .padding(top = 4.dp)
                    .heightIn(min = 48.dp)
            ) {
                if (isError) {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(actionLabel)
            }
        }
    }
}

data class LiquidNavItem(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val badgeCount: Int = 0
)

/**
 * Floating iOS 27-inspired liquid glass bottom dock with a smoothly sliding
 * luminous capsule indicator and bouncy active icon scaling.
 */
@Composable
fun LiquidPillNavBar(
    items: List<LiquidNavItem>,
    selectedId: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (items.isEmpty()) return
    val glass = LocalLocketGlass.current
    val selectedIndex = items.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color.Transparent,
                        glass.canvasBottom.copy(alpha = 0.72f),
                        glass.canvasBottom.copy(alpha = 0.94f)
                    )
                )
            )
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                // M-11: grows with font scale (definite height for the
                // sliding capsule's fillMaxHeight).
                .height(
                    (72f * androidx.compose.ui.platform.LocalDensity.current
                        .fontScale.coerceIn(1f, 1.4f)).dp
                )
                .drawBehind {
                    drawRoundRect(
                        color = glass.shadowColor.copy(alpha = if (glass.isDark) 0.45f else 0.16f),
                        topLeft = Offset(10f, 14f),
                        size = androidx.compose.ui.geometry.Size(size.width - 20f, size.height),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(36.dp.toPx(), 36.dp.toPx())
                    )
                }
                .clip(RoundedCornerShape(36.dp))
                .background(glass.glassDock)
                .border(
                    width = 1.dp,
                    brush = Brush.verticalGradient(
                        listOf(glass.specularHighlight, glass.glassBorder, glass.glassBorderSubtle)
                    ),
                    shape = RoundedCornerShape(36.dp)
                )
                .padding(horizontal = 6.dp, vertical = 6.dp)
        ) {
            val slotWidth = maxWidth / items.size
            val pillOffset by animateDpAsState(
                targetValue = slotWidth * selectedIndex,
                animationSpec = LocketMotion.pillSlideSpring(),
                label = "nav_liquid_slide"
            )
            val primaryColor = MaterialTheme.colorScheme.primary

            // Sliding liquid glass capsule behind the active tab
            Box(
                modifier = Modifier
                    .offset(x = pillOffset)
                    .width(slotWidth)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(30.dp))
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                primaryColor.copy(alpha = if (glass.isDark) 0.26f else 0.14f),
                                primaryColor.copy(alpha = if (glass.isDark) 0.12f else 0.06f)
                            )
                        )
                    )
                    .border(
                        width = 1.dp,
                        color = primaryColor.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(30.dp)
                    )
            )

            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items.forEach { item ->
                    val selected = item.id == selectedId
                    val tint by animateColorAsState(
                        if (selected) glass.accentText else MaterialTheme.colorScheme.onSurfaceVariant,
                        animationSpec = LocketMotion.snappySpring(),
                        label = "nav_tint"
                    )
                    val iconScale by animateFloatAsState(
                        if (selected) 1.14f else 0.96f,
                        animationSpec = LocketMotion.bouncySpring(),
                        label = "nav_icon_scale"
                    )
                    val a11yDesc = if (item.badgeCount > 0) {
                        "${item.label}، ${PersianFormat.formatInt(item.badgeCount)} مورد نیاز به بررسی"
                    } else {
                        item.label
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(27.dp))
                            .semantics(mergeDescendants = true) {
                                contentDescription = a11yDesc
                            }
                            .selectable(
                                selected = selected,
                                role = Role.Tab,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onSelect(item.id) }
                            )
                            .testTag("nav_${item.id}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Box {
                                Icon(
                                    imageVector = item.icon,
                                    contentDescription = null,
                                    tint = tint,
                                    modifier = Modifier
                                        .size(22.dp)
                                        .scale(iconScale)
                                )
                                if (item.badgeCount > 0) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .align(Alignment.TopEnd)
                                            .offset(x = 2.dp, y = (-2).dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.error)
                                    )
                                }
                            }
                            Text(
                                text = item.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = tint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 2.dp),
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Exact Jalali Date Picker Dialog.
 * Weekday columns strictly run Saturday (ش) through Friday (ج) in RTL order.
 */
@Composable
fun JalaliDatePickerDialog(
    initialDate: JalaliDate,
    onDismiss: () -> Unit,
    onConfirm: (JalaliDate) -> Unit
) {
    var displayYear by remember { mutableIntStateOf(initialDate.year) }
    var displayMonth by remember { mutableIntStateOf(initialDate.month) }
    var slideForward by remember { mutableStateOf(true) }
    var selected by remember { mutableStateOf(initialDate) }
    val today = remember { JalaliCalendar.today() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        GlassCard(
            elevated = true,
            shape = RoundedCornerShape(30.dp),
            padding = 18.dp,
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .widthIn(max = 400.dp)
                .fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = {
                    slideForward = false
                    val prev = JalaliCalendar.addMonths(JalaliDate(displayYear, displayMonth, 1), -1)
                    displayYear = prev.year
                    displayMonth = prev.month
                }) {
                    Icon(
                        Icons.Rounded.KeyboardArrowRight, // H-11: prev month in RTL points right (non-mirrored)
                        contentDescription = "ماه قبل"
                    )
                }
                Text(
                    text = "${JalaliCalendar.monthName(displayMonth)} ${PersianFormat.toPersianDigits(displayYear.toString())}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                IconButton(onClick = {
                    slideForward = true
                    val next = JalaliCalendar.addMonths(JalaliDate(displayYear, displayMonth, 1), 1)
                    displayYear = next.year
                    displayMonth = next.month
                }) {
                    Icon(
                        Icons.Rounded.KeyboardArrowLeft, // H-11: next month in RTL points left (non-mirrored)
                        contentDescription = "ماه بعد"
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                JalaliCalendar.WEEKDAY_NAMES_SHORT.forEachIndexed { idx, dayName ->
                    Text(
                        text = dayName,
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (idx == 6) MaterialTheme.colorScheme.error.copy(alpha = 0.85f)
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            AnimatedContent(
                targetState = displayYear to displayMonth,
                transitionSpec = {
                    val dir = if (slideForward) -1 else 1
                    (fadeIn(tween(180)) + slideInHorizontally { dir * it / 4 }) togetherWith
                        (fadeOut(tween(140)) + slideOutHorizontally { -dir * it / 4 })
                },
                label = "jalali_month_slide"
            ) { (y, m) ->
                val cells = remember(y, m) { JalaliCalendar.buildMonthGrid(y, m) }
                Column {
                    cells.chunked(7).forEach { week ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            week.forEachIndexed { dayCol, date ->
                                if (date == null) {
                                    Spacer(modifier = Modifier.weight(1f).height(48.dp))
                                } else {
                                    val isSelected = date == selected
                                    val isToday = date == today
                                    val circleScale by animateFloatAsState(
                                        if (isSelected) 1f else 0.92f,
                                        animationSpec = LocketMotion.bouncySpring(),
                                        label = "jalali_day_scale"
                                    )
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .clip(CircleShape)
                                            .clickable { selected = date },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(38.dp)
                                                .scale(circleScale)
                                                .clip(CircleShape)
                                                .background(
                                                    when {
                                                        isSelected -> MaterialTheme.colorScheme.primary
                                                        isToday -> MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                                        else -> Color.Transparent
                                                    }
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = PersianFormat.toPersianDigits(date.day.toString()),
                                                color = when {
                                                    isSelected -> MaterialTheme.colorScheme.onPrimary
                                                    dayCol == 6 -> MaterialTheme.colorScheme.error.copy(alpha = 0.9f)
                                                    else -> MaterialTheme.colorScheme.onSurface
                                                },
                                                fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.Normal,
                                                fontSize = 13.sp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                TextButton(
                    onClick = {
                        displayYear = today.year
                        displayMonth = today.month
                        selected = today
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("امروز") }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("انصراف") }
                Button(
                    onClick = { onConfirm(selected) },
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("jalali_picker_confirm")
                ) { Text("تأیید") }
            }
        }
    }
}

/**
 * C-05: Latin strings (TOTP codes, passwords, tokens, recovery keys, invite
 * codes, card tails, emails, usernames) must render strictly LTR even inside
 * the app's forced-RTL layout — otherwise a TOTP code "123 456" is displayed
 * as "456 123". Wraps the text in an LTR layout direction AND forces
 * [TextDirection.Ltr] on the paragraph itself.
 */
@Composable
fun LtrText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    fontFamily: FontFamily? = null,
    fontWeight: FontWeight? = null,
    fontSize: TextUnit = TextUnit.Unspecified,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    textAlign: TextAlign? = null,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null
) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Text(
            text = text,
            modifier = modifier,
            style = style.copy(textDirection = TextDirection.Ltr),
            color = color,
            fontFamily = fontFamily,
            fontWeight = fontWeight,
            fontSize = fontSize,
            letterSpacing = letterSpacing,
            maxLines = maxLines,
            overflow = overflow,
            textAlign = textAlign,
            onTextLayout = onTextLayout ?: {}
        )
    }
}

/**
 * C-04: single ref-counted owner of FLAG_SECURE per window.
 *
 * Previously every [ScreenCaptureProtectionEffect] cleared the flag on
 * dispose, so leaving Vault/Lock removed protection even while the global
 * screen-protection setting (MainActivity) was still on. Now each effect
 * acquires/releases a reference and the flag is cleared only when the last
 * reference goes away.
 */
object SecureWindowFlagController {
    private val refCounts = HashMap<Window, Int>()

    @Synchronized
    fun acquire(window: Window) {
        val count = (refCounts[window] ?: 0) + 1
        refCounts[window] = count
        if (count == 1) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    @Synchronized
    fun release(window: Window) {
        val count = (refCounts[window] ?: 0) - 1
        if (count <= 0) {
            refCounts.remove(window)
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            refCounts[window] = count
        }
    }

    @Synchronized
    fun refCount(window: Window): Int = refCounts[window] ?: 0
}

/**
 * Enables Android FLAG_SECURE while sensitive screens (Lock, Vault, Recovery Key) are visible
 * to block screenshots and screen recording. Nested effects are ref-counted
 * via [SecureWindowFlagController] (C-04), so disposing an inner effect never
 * clears protection an outer effect still holds.
 *
 * Skips FLAG_SECURE only on debug emulator builds so streaming preview emulators do not render
 * a solid black screen. Real physical devices and all release builds always enforce FLAG_SECURE.
 */
@Composable
fun ScreenCaptureProtectionEffect(
    enabled: Boolean = true,
    bypassEmulatorPreviewGuard: Boolean = false
) {
    val context = LocalContext.current
    val shouldApply = remember(enabled, bypassEmulatorPreviewGuard) {
        enabled && (bypassEmulatorPreviewGuard || !(BuildConfig.DEBUG && isLikelyEmulator()))
    }
    DisposableEffect(shouldApply, context) {
        val window = (context as? Activity)?.window
        if (shouldApply && window != null) {
            SecureWindowFlagController.acquire(window)
        }
        onDispose {
            if (shouldApply && window != null) {
                SecureWindowFlagController.release(window)
            }
        }
    }
}

private fun isLikelyEmulator(): Boolean {
    val fp = Build.FINGERPRINT.lowercase()
    val model = Build.MODEL.lowercase()
    val product = Build.PRODUCT.lowercase()
    val hardware = Build.HARDWARE.lowercase()
    val board = Build.BOARD.lowercase()
    val manufacturer = Build.MANUFACTURER.lowercase()
    return fp.startsWith("generic") ||
        fp.startsWith("unknown") ||
        (fp.contains("test-keys") && (model.contains("sdk") || hardware.contains("ranchu") || hardware.contains("goldfish") || hardware.contains("cutf"))) ||
        model.contains("google_sdk") ||
        model.contains("emulator") ||
        model.contains("android sdk built for") ||
        hardware.contains("goldfish") ||
        hardware.contains("ranchu") ||
        hardware.contains("cutf") ||
        board.contains("goldfish") ||
        board.contains("cutf") ||
        product.contains("sdk_gphone") ||
        product.contains("sdk_x86") ||
        product.contains("emulator") ||
        product.contains("simulator") ||
        product.contains("vsoc") ||
        product.contains("cutf") ||
        manufacturer.contains("genymotion")
}

/** Layered luminous glass Locket emblem badge with optional gentle breathing halo. */
@Composable
fun LocketMarkBadge(
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    animate: Boolean = false
) {
    val primary = MaterialTheme.colorScheme.primary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val animationsEnabled = rememberAnimationsEnabled()
    val pulse by if (animate && animationsEnabled) {
        rememberInfiniteTransition(label = "locket_halo").animateFloat(
            initialValue = 0.20f,
            targetValue = 0.44f,
            animationSpec = infiniteRepeatable(
                animation = tween(2200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "halo_alpha"
        )
    } else {
        remember { mutableFloatStateOf(0.24f) }
    }
    val shape = RoundedCornerShape(size * 0.30f)

    Box(
        modifier = modifier
            .size(size)
            .drawBehind {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(primary.copy(alpha = pulse), Color.Transparent),
                        radius = this.size.maxDimension * 1.15f
                    ),
                    radius = this.size.maxDimension * 1.15f
                )
            }
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(primary, tertiary)
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.14f))
                ),
                shape = shape
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.Lock,
            contentDescription = "نشان لاکت",
            tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size(size * 0.50f)
        )
    }
}
