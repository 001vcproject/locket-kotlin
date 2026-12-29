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
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketMotion

/**
 * Full-screen ambient tri-stop canvas with gently breathing, drifting aurora orbs
 * inspired by iOS 27 spatial liquid depth.
 */
@Composable
internal fun rememberAnimationsEnabled(): Boolean = LocalAnimationsEnabled.current

@Composable
fun LocketAmbientBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val glass = LocalLocketGlass.current
    val canvasBrush = remember(glass.canvasTop, glass.canvasMid, glass.canvasBottom) {
        Brush.verticalGradient(listOf(glass.canvasTop, glass.canvasMid, glass.canvasBottom))
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(canvasBrush)
    ) {
        // Static, single-pass subtle top tonal warmth — zero continuous animation loops for smooth 60fps & battery savings.
        if (glass.orbPrimary.alpha > 0f) {
            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val topGlow = Brush.radialGradient(
                            colors = listOf(glass.orbPrimary, Color.Transparent),
                            center = Offset(size.width * 0.5f, 0f),
                            radius = size.maxDimension * 0.62f
                        )
                        onDrawBehind {
                            drawRect(brush = topGlow)
                        }
                    }
            )
        }
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            content()
        }
    }
}

/** Layered frosted liquid-glass card with cached brushes and zero-overhead static path for smooth list scrolling. */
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
    val animationsEnabled = LocalAnimationsEnabled.current
    val bgBrush = remember(glass.isDark, glass.glassSurface, glass.glassElevated, elevated, accentTint) {
        val base = when {
            accentTint != null && glass.isDark -> androidx.compose.ui.graphics.lerp(glass.glassSurface, accentTint, 0.10f)
            accentTint != null -> androidx.compose.ui.graphics.lerp(glass.glassElevated, accentTint, 0.045f)
            elevated -> glass.glassElevated
            else -> glass.glassSurface
        }
        SolidColor(base)
    }
    val borderBrush = remember(glass.isDark, glass.glassBorder, glass.glassBorderSubtle, elevated, accentTint) {
        SolidColor(
            when {
                accentTint != null -> accentTint.copy(alpha = if (glass.isDark) 0.28f else 0.18f)
                elevated -> glass.glassBorder
                else -> glass.glassBorderSubtle
            }
        )
    }

    val finalModifier = if (onClick != null) {
        val interactionSource = remember { MutableInteractionSource() }
        val pressed by interactionSource.collectIsPressedAsState()
        val scaleState = animateFloatAsState(
            targetValue = if (pressed) 0.976f else 1f,
            animationSpec = LocketMotion.pressSpring(animationsEnabled),
            label = "glass_press_scale"
        )
        modifier
            .graphicsLayer {
                val s = scaleState.value
                scaleX = s
                scaleY = s
            }
            .clip(shape)
            .background(bgBrush)
            .border(width = 0.75.dp, brush = borderBrush, shape = shape)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = (accentTint ?: MaterialTheme.colorScheme.primary).copy(alpha = 0.16f)),
                role = Role.Button,
                onClick = onClick
            )
            .padding(padding)
    } else {
        modifier
            .clip(shape)
            .background(bgBrush)
            .border(width = 0.75.dp, brush = borderBrush, shape = shape)
            .padding(padding)
    }

    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Column(modifier = finalModifier, content = content)
    }
}

/** Smooth non-collapsing reveal animation that respects system reduced-motion settings. */
@Composable
fun AnimatedEntrance(
    delayMs: Int = 0,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    if (!animationsEnabled) {
        Box(modifier = modifier) { content() }
        return
    }
    val offsetPx = with(LocalDensity.current) { 12.dp.toPx() }
    // Saveable so scrolling an item out of a LazyColumn (or switching tabs)
    // does not replay the entrance every time it recomposes.
    var played by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val progress = remember { Animatable(if (played) 1f else 0f) }
    val cappedDelay = delayMs.coerceIn(0, 90)
    LaunchedEffect(Unit) {
        if (played) {
            progress.snapTo(1f)
            return@LaunchedEffect
        }
        if (cappedDelay > 0) kotlinx.coroutines.delay(cappedDelay.toLong())
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 220, easing = LocketMotion.FluidEase)
        )
        played = true
    }
    Box(
        modifier = modifier.graphicsLayer {
            val p = progress.value
            alpha = (0.35f + 0.65f * p).coerceIn(0f, 1f)
            translationY = (1f - p) * offsetPx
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
    val animationsEnabled = LocalAnimationsEnabled.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !busy) 0.976f else 1f,
        animationSpec = LocketMotion.pressSpring(animationsEnabled),
        label = "primary_cta_scale"
    )
    val shape = RoundedCornerShape(16.dp)
    val bgColor = if (enabled) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    }
    val contentColor = if (enabled) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(bgColor)
            .border(
                width = 0.75.dp,
                color = if (enabled) Color.White.copy(alpha = 0.18f) else Color.Transparent,
                shape = shape
            )
            .clickable(
                enabled = enabled && !busy,
                interactionSource = interaction,
                indication = ripple(color = contentColor.copy(alpha = 0.22f)),
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = 20.dp, vertical = 13.dp),
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = busy,
            transitionSpec = {
                (fadeIn(LocketMotion.smoothTween(160, animationsEnabled)) +
                    scaleIn(initialScale = 0.92f, animationSpec = LocketMotion.smoothTween(180, animationsEnabled))) togetherWith
                    (fadeOut(LocketMotion.exitTween(100, animationsEnabled)) +
                        scaleOut(targetScale = 0.92f, animationSpec = LocketMotion.exitTween(100, animationsEnabled)))
            },
            label = "primary_cta_content"
        ) { isBusy ->
            if (isBusy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    color = contentColor,
                    strokeWidth = 2.4.dp
                )
            } else {
                Text(
                    text = text,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = contentColor
                )
            }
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
        focusedContainerColor = if (glass.isDark) Color(0xFF1A2232) else Color.White,
        unfocusedContainerColor = if (glass.isDark) Color(0xFF141A26) else Color(0xFFF9FAFC),
        focusedBorderColor = MaterialTheme.colorScheme.primary,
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
                    // Full-strength onSurfaceVariant: the 0.72 alpha dropped
                    // placeholder contrast below AA on the glass surface.
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    // The field itself carries the label (below); don't let
                    // TalkBack read the placeholder as a separate node.
                    modifier = Modifier.clearAndSetSemantics {}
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
                modifier = Modifier
                    .fillMaxWidth()
                    // Persistent label: placeholder text alone disappears
                    // once typing starts and is not a field label.
                    .semantics { contentDescription = placeholder }
            )
        }
        val animationsEnabled = LocalAnimationsEnabled.current
        AnimatedVisibility(
            visible = query.isNotEmpty(),
            enter = fadeIn(LocketMotion.smoothTween(150, animationsEnabled)) +
                scaleIn(initialScale = 0.82f, animationSpec = LocketMotion.snappySpring(animationsEnabled)),
            exit = fadeOut(LocketMotion.exitTween(100, animationsEnabled)) +
                scaleOut(targetScale = 0.82f, animationSpec = LocketMotion.exitTween(100, animationsEnabled))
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

/** Smooth iOS 27-style GPU-accelerated sliding liquid segmented control. */
@Composable
fun LiquidSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    if (options.isEmpty()) return
    val glass = LocalLocketGlass.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val safeIndex = selectedIndex.coerceIn(0, options.lastIndex)
    val fontScale = LocalDensity.current.fontScale
    // 48dp minimum touch target per segment plus the 4dp container padding
    // on each side; the old 48dp total left only a 40dp tappable segment.
    val controlHeight = (48f * fontScale.coerceIn(1f, 1.6f) + 8f).dp
    val density = LocalDensity.current

    val containerBg = if (glass.isDark) Color(0xFF171E2B) else Color(0xFFE5EAF1)
    val thumbColor = if (glass.isDark) Color(0xFF273145) else Color.White
    val thumbBorderColor = if (glass.isDark) Color(0x28FFFFFF) else Color(0x140F172A)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(controlHeight)
            .clip(RoundedCornerShape(22.dp))
            .background(containerBg)
            .border(width = 0.75.dp, color = glass.glassBorderSubtle, shape = RoundedCornerShape(22.dp))
            .padding(4.dp)
    ) {
        val segmentWidth = maxWidth / options.size
        val segmentWidthPx = with(density) { segmentWidth.toPx() }
        val animIndexState = animateFloatAsState(
            targetValue = safeIndex.toFloat(),
            animationSpec = LocketMotion.pillSlideSpring(animationsEnabled),
            label = "segmented_thumb_index"
        )

        // Calm elevated capsule thumb moved purely on RenderThread (zero layout pass per frame).
        Box(
            modifier = Modifier
                .graphicsLayer {
                    val offsetPx = animIndexState.value * segmentWidthPx
                    translationX = if (isRtl) -offsetPx else offsetPx
                }
                .width(segmentWidth)
                .fillMaxHeight()
                .clip(RoundedCornerShape(18.dp))
                .background(thumbColor)
                .border(width = 0.75.dp, color = thumbBorderColor, shape = RoundedCornerShape(18.dp))
        )

        Row(modifier = Modifier.fillMaxSize()) {
            options.forEachIndexed { idx, label ->
                val isSelected = idx == safeIndex
                val interaction = remember { MutableInteractionSource() }
                val pressed by interaction.collectIsPressedAsState()
                val textScaleState = animateFloatAsState(
                    targetValue = if (pressed) 0.94f else 1f,
                    animationSpec = LocketMotion.pressSpring(animationsEnabled),
                    label = "seg_label_scale"
                )
                val textColor by animateColorAsState(
                    targetValue = if (isSelected) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    animationSpec = LocketMotion.snappySpring(animationsEnabled),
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
                            interactionSource = interaction,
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
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .graphicsLayer {
                                val s = textScaleState.value
                                scaleX = s
                                scaleY = s
                            }
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }
}

/**
 * Displays integer Toman from exact Rial or fixed dots with smooth rolling
 * crossfade (respects reduced motion). Renders the numeric value larger than
 * the «تومان» unit and automatically shrinks font size so amounts never
 * ellipsize on narrow 360dp screens or 1.3x font scale.
 */
@Composable
fun PrivacyAmountText(
    rial: Long,
    hideAmounts: Boolean,
    modifier: Modifier = Modifier,
    showUnit: Boolean = true,
    showSign: Boolean = false,
    animateChanges: Boolean = true,
    color: Color = MaterialTheme.colorScheme.onSurface,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.titleMedium
) {
    val displayNumber = remember(rial, hideAmounts, showSign) {
        Money.formatTomanFromRial(
            rial = rial,
            hideAmounts = hideAmounts,
            showUnit = false,
            showSign = showSign
        )
    }
    val unitSuffix = if (showUnit && !hideAmounts) "تومان" else ""
    val animationsEnabled = LocalAnimationsEnabled.current

    if (!animationsEnabled || !animateChanges) {
        FitAmountLine(
            numberText = displayNumber,
            unitText = unitSuffix,
            color = color,
            style = style,
            modifier = modifier
        )
        return
    }
    val key = "$displayNumber|$unitSuffix"
    AnimatedContent(
        targetState = key,
        transitionSpec = {
            ((fadeIn(LocketMotion.smoothTween(180, true)) + slideInVertically(LocketMotion.smoothTween(200, true)) { it / 5 }) togetherWith
                (fadeOut(LocketMotion.exitTween(110, true)) + slideOutVertically(LocketMotion.exitTween(110, true)) { -it / 5 }))
                .using(SizeTransform(clip = false))
        },
        modifier = modifier,
        label = "privacy_amount_crossfade"
    ) { stateKey ->
        val sepIdx = stateKey.indexOf('|')
        val shownNumber = if (sepIdx >= 0) stateKey.substring(0, sepIdx) else stateKey
        val shownUnit = if (sepIdx >= 0) stateKey.substring(sepIdx + 1) else ""
        FitAmountLine(
            numberText = shownNumber,
            unitText = shownUnit,
            color = color,
            style = style
        )
    }
}

@Composable
private fun FitAmountLine(
    numberText: String,
    unitText: String,
    color: Color,
    style: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier
) {
    val baseSize = if (style.fontSize.value.isFinite() && style.fontSize.value > 0f) style.fontSize else 16.sp
    var scale by remember(numberText, unitText, baseSize) { mutableFloatStateOf(1f) }
    // Floor: shrink far enough that long amounts fit instead of clipping
    // digits at the old 0.62 floor (16sp -> 10sp still overflowed narrow
    // rows). 8sp is the readable floor; below 0.62 scale the «تومان» unit
    // is dropped first so the digits themselves always survive.
    val minScale = (8f / baseSize.value).coerceIn(0.35f, 1f)
    val effectiveSize = (baseSize.value * scale).sp
    val unitSize = (effectiveSize.value * 0.66f).coerceAtLeast(8f).sp
    val shownUnit = if (scale >= 0.62f) unitText else ""

    val annotated = remember(numberText, shownUnit, effectiveSize, unitSize, color) {
        androidx.compose.ui.text.buildAnnotatedString {
            append(numberText)
            if (shownUnit.isNotEmpty()) {
                append(" ")
                pushStyle(
                    androidx.compose.ui.text.SpanStyle(
                        fontSize = unitSize,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        color = color
                    )
                )
                append(shownUnit)
                pop()
            }
        }
    }

    Text(
        text = annotated,
        color = color,
        style = style.copy(
            fontSize = effectiveSize,
            fontFeatureSettings = style.fontFeatureSettings ?: "tnum"
        ),
        maxLines = 1,
        softWrap = false,
        // Ellipsis (visible) rather than Clip (silent digit loss) if the
        // container is still too narrow at the readable floor.
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { result ->
            if (result.didOverflowWidth && scale > minScale) {
                scale = (scale * 0.92f).coerceAtLeast(minScale)
            }
        },
        modifier = modifier
    )
}

/** Subtle frosted shimmer placeholder card for loading states (respects reduced motion). */
@Composable
fun LocketSkeletonCard(
    modifier: Modifier = Modifier,
    lines: Int = 2,
    leadingSize: Dp = 42.dp
) {
    val glass = LocalLocketGlass.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val alphaState = if (animationsEnabled) {
        rememberInfiniteTransition(label = "skeleton_pulse").animateFloat(
            initialValue = 0.06f,
            targetValue = 0.14f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "skeleton_alpha"
        )
    } else {
        remember { mutableFloatStateOf(0.09f) }
    }
    val baseColor = if (glass.isDark) Color.White else Color(0xFF0F172A)
    GlassCard(modifier = modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(leadingSize)
                    .clip(RoundedCornerShape(14.dp))
                    .drawBehind { drawRect(baseColor.copy(alpha = alphaState.value)) }
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (i in 0 until lines) {
                    val widthFrac = if (i == 0) 0.58f else 0.82f - (i * 0.12f).coerceAtMost(0.4f)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(widthFrac)
                            .height(if (i == 0) 14.dp else 10.dp)
                            .clip(CircleShape)
                            .drawBehind { drawRect(baseColor.copy(alpha = alphaState.value)) }
                    )
                }
            }
        }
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
