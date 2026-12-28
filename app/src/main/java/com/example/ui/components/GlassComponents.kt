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
    val animationsEnabled = LocalAnimationsEnabled.current
    val driftAState: State<Float>
    val driftBState: State<Float>
    if (animationsEnabled) {
        val infinite = rememberInfiniteTransition(label = "ambient_aurora")
        driftAState = infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 18_000, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "orb_drift_a"
        )
        driftBState = infinite.animateFloat(
            initialValue = 1f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 22_000, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "orb_drift_b"
        )
    } else {
        driftAState = remember { mutableFloatStateOf(0.25f) }
        driftBState = remember { mutableFloatStateOf(0.75f) }
    }

    val canvasBrush = remember(glass.canvasTop, glass.canvasMid, glass.canvasBottom) {
        Brush.verticalGradient(listOf(glass.canvasTop, glass.canvasMid, glass.canvasBottom))
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(canvasBrush)
    ) {
        // Zero-allocation ambient orbs: brushes are built once in drawWithCache and moved via matrix transform.
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val unitRadius = 100f
                    val orb1 = Brush.radialGradient(
                        colors = listOf(glass.orbPrimary, Color.Transparent),
                        center = Offset.Zero,
                        radius = unitRadius
                    )
                    val orb2 = Brush.radialGradient(
                        colors = listOf(glass.orbSecondary, Color.Transparent),
                        center = Offset.Zero,
                        radius = unitRadius
                    )
                    val orb3 = Brush.radialGradient(
                        colors = listOf(glass.orbTertiary, Color.Transparent),
                        center = Offset.Zero,
                        radius = unitRadius
                    )
                    onDrawBehind {
                        val driftA = driftAState.value
                        val driftB = driftBState.value
                        val s1 = (size.maxDimension * (0.48f + 0.05f * driftA)) / unitRadius
                        withTransform({
                            translate(
                                left = size.width * (0.76f + 0.14f * driftA),
                                top = size.height * (0.08f + 0.08f * driftB)
                            )
                            scale(s1, s1, Offset.Zero)
                        }) {
                            drawCircle(brush = orb1, radius = unitRadius, center = Offset.Zero)
                        }

                        val s2 = (size.maxDimension * (0.44f + 0.04f * driftB)) / unitRadius
                        withTransform({
                            translate(
                                left = size.width * (0.10f + 0.12f * driftB),
                                top = size.height * (0.64f + 0.10f * driftA)
                            )
                            scale(s2, s2, Offset.Zero)
                        }) {
                            drawCircle(brush = orb2, radius = unitRadius, center = Offset.Zero)
                        }

                        val s3 = (size.maxDimension * 0.36f) / unitRadius
                        withTransform({
                            translate(
                                left = size.width * (0.88f - 0.10f * driftA),
                                top = size.height * (0.82f - 0.06f * driftB)
                            )
                            scale(s3, s3, Offset.Zero)
                        }) {
                            drawCircle(brush = orb3, radius = unitRadius, center = Offset.Zero)
                        }
                    }
                }
        )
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
        val bgTop = when {
            accentTint != null -> accentTint.copy(alpha = if (glass.isDark) 0.15f else 0.09f)
            elevated -> glass.glassElevated
            else -> glass.glassSurface
        }
        val bgBottom = when {
            accentTint != null -> if (glass.isDark) Color(0x10FFFFFF) else glass.glassElevated
            elevated -> glass.glassSurface
            else -> glass.glassSurface.copy(alpha = glass.glassSurface.alpha * 0.74f)
        }
        Brush.verticalGradient(listOf(bgTop, bgBottom))
    }
    val borderBrush = remember(glass.isDark, glass.glassBorder, glass.glassBorderSubtle, glass.specularHighlight, elevated, accentTint) {
        Brush.verticalGradient(
            listOf(
                when {
                    accentTint != null -> accentTint.copy(alpha = if (glass.isDark) 0.38f else 0.26f)
                    elevated -> glass.specularHighlight
                    else -> glass.glassBorder
                },
                glass.glassBorder.copy(alpha = if (glass.isDark) 0.12f else 0.08f),
                glass.glassBorderSubtle
            )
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
            .border(width = 1.dp, brush = borderBrush, shape = shape)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = (accentTint ?: MaterialTheme.colorScheme.primary).copy(alpha = 0.18f)),
                onClick = onClick
            )
            .padding(padding)
    } else {
        modifier
            .clip(shape)
            .background(bgBrush)
            .border(width = 1.dp, brush = borderBrush, shape = shape)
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
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (delayMs > 0) kotlinx.coroutines.delay(delayMs.toLong())
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 280, easing = LocketMotion.FluidEase)
        )
    }
    Box(
        modifier = modifier.graphicsLayer {
            val p = progress.value
            alpha = (0.24f + 0.76f * p).coerceIn(0f, 1f)
            translationY = (1f - p) * 18f
            val s = 0.988f + 0.012f * p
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
    val controlHeight = (48f * fontScale.coerceIn(1f, 1.6f)).dp
    val density = LocalDensity.current

    val containerBg = if (glass.isDark) Color(0x18FFFFFF) else Color(0xE6E4ECF7)
    val containerBorder = remember(glass.glassBorder, glass.glassBorderSubtle) {
        Brush.verticalGradient(listOf(glass.glassBorder, glass.glassBorderSubtle))
    }
    val primary = MaterialTheme.colorScheme.primary
    val thumbBg = remember(primary, glass.isDark) {
        Brush.verticalGradient(
            listOf(
                primary.copy(alpha = 0.98f),
                primary.copy(alpha = if (glass.isDark) 0.82f else 0.86f)
            )
        )
    }
    val thumbBorder = remember {
        Brush.verticalGradient(
            listOf(Color.White.copy(alpha = 0.36f), Color.White.copy(alpha = 0.08f))
        )
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(controlHeight)
            .clip(RoundedCornerShape(24.dp))
            .background(containerBg)
            .border(width = 1.dp, brush = containerBorder, shape = RoundedCornerShape(24.dp))
            .padding(4.dp)
    ) {
        val segmentWidth = maxWidth / options.size
        val segmentWidthPx = with(density) { segmentWidth.toPx() }
        val animIndexState = animateFloatAsState(
            targetValue = safeIndex.toFloat(),
            animationSpec = LocketMotion.pillSlideSpring(animationsEnabled),
            label = "segmented_thumb_index"
        )

        // Sliding luminous glass thumb moved purely on RenderThread (zero layout pass per frame).
        Box(
            modifier = Modifier
                .graphicsLayer {
                    val offsetPx = animIndexState.value * segmentWidthPx
                    translationX = if (isRtl) -offsetPx else offsetPx
                }
                .width(segmentWidth)
                .fillMaxHeight()
                .clip(RoundedCornerShape(20.dp))
                .background(thumbBg)
                .border(width = 1.dp, brush = thumbBorder, shape = RoundedCornerShape(20.dp))
        )

        Row(modifier = Modifier.fillMaxSize()) {
            options.forEachIndexed { idx, label ->
                val isSelected = idx == safeIndex
                val interaction = remember { MutableInteractionSource() }
                val pressed by interaction.collectIsPressedAsState()
                val textScaleState = animateFloatAsState(
                    targetValue = if (pressed) 0.93f else 1f,
                    animationSpec = LocketMotion.pressSpring(animationsEnabled),
                    label = "seg_label_scale"
                )
                val textColor by animateColorAsState(
                    targetValue = if (isSelected) MaterialTheme.colorScheme.onPrimary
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

/** Displays integer Toman from exact Rial or fixed dots with smooth rolling crossfade (respects reduced motion). */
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
    val text = remember(rial, hideAmounts, showUnit, showSign) {
        Money.formatTomanFromRial(
            rial = rial,
            hideAmounts = hideAmounts,
            showUnit = showUnit,
            showSign = showSign
        )
    }
    val animationsEnabled = LocalAnimationsEnabled.current
    if (!animationsEnabled) {
        Text(
            text = text,
            color = color,
            style = style,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier
        )
        return
    }
    AnimatedContent(
        targetState = text,
        transitionSpec = {
            (fadeIn(LocketMotion.smoothTween(190, true)) + slideInVertically(LocketMotion.smoothTween(220, true)) { it / 5 }) togetherWith
                (fadeOut(LocketMotion.exitTween(120, true)) + slideOutVertically(LocketMotion.exitTween(120, true)) { -it / 5 })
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
