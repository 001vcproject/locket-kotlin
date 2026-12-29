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


import androidx.compose.ui.platform.LocalDensity
import com.example.ui.theme.LocalAnimationsEnabled

/** Dock capsule height; grows with font scale (capped) so labels never clip. */
internal fun locketDockHeight(fontScale: Float): Dp =
    (68f * fontScale.coerceIn(1f, 1.4f)).dp

/**
 * Bottom clearance content needs so its last item can scroll clear of the
 * floating dock: navigation-bar inset + dock vertical padding (10+10) +
 * dock height + [extra] breathing room. The old fixed 120dp hid content
 * behind the dock with 3-button navigation or large font scale.
 */
internal fun locketDockClearance(fontScale: Float, navBarBottom: Dp, extra: Dp = 32.dp): Dp =
    navBarBottom + 20.dp + locketDockHeight(fontScale) + extra

@Composable
fun rememberLocketDockBottomPadding(extra: Dp = 32.dp): Dp {
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    return locketDockClearance(LocalDensity.current.fontScale, navBottom, extra)
}

data class LiquidNavItem(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val badgeCount: Int = 0
)

/**
 * Floating iOS 27-inspired liquid glass bottom dock with a GPU-accelerated sliding
 * luminous capsule indicator and physical press scaling (reduced-motion aware).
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
    val animationsEnabled = LocalAnimationsEnabled.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = LocalDensity.current
    val selectedIndex = items.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
    val dockFadeBrush = remember(glass.canvasBottom) {
        Brush.verticalGradient(
            listOf(
                Color.Transparent,
                glass.canvasBottom.copy(alpha = 0.65f),
                glass.canvasBottom.copy(alpha = 0.92f)
            )
        )
    }
    val dockBorderColor = if (glass.isDark) glass.glassBorder else glass.glassBorderSubtle
    val primaryColor = MaterialTheme.colorScheme.primary
    val pillColor = primaryColor.copy(alpha = if (glass.isDark) 0.18f else 0.10f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(dockFadeBrush)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .height(locketDockHeight(density.fontScale))
                .shadow(
                    elevation = if (glass.isDark) 8.dp else 6.dp,
                    shape = RoundedCornerShape(34.dp),
                    ambientColor = glass.shadowColor,
                    spotColor = glass.shadowColor
                )
                .clip(RoundedCornerShape(34.dp))
                .background(glass.glassDock)
                .border(width = 0.75.dp, color = dockBorderColor, shape = RoundedCornerShape(34.dp))
                .padding(horizontal = 6.dp, vertical = 6.dp)
        ) {
            val slotWidth = maxWidth / items.size
            val slotWidthPx = with(density) { slotWidth.toPx() }
            val animIndexState = animateFloatAsState(
                targetValue = selectedIndex.toFloat(),
                animationSpec = LocketMotion.pillSlideSpring(animationsEnabled),
                label = "nav_liquid_slide"
            )

            // Sliding calm capsule indicator moved purely on RenderThread (zero relayout per frame)
            Box(
                modifier = Modifier
                    .graphicsLayer {
                        val offsetPx = animIndexState.value * slotWidthPx
                        translationX = if (isRtl) -offsetPx else offsetPx
                    }
                    .width(slotWidth)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(28.dp))
                    .background(pillColor)
            )

            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items.forEach { item ->
                    key(item.id) {
                    val selected = item.id == selectedId
                    val interaction = remember { MutableInteractionSource() }
                    val pressed by interaction.collectIsPressedAsState()
                    val tint by animateColorAsState(
                        if (selected) glass.accentText else MaterialTheme.colorScheme.onSurfaceVariant,
                        animationSpec = LocketMotion.snappySpring(animationsEnabled),
                        label = "nav_tint"
                    )
                    val iconScaleState = animateFloatAsState(
                        targetValue = when {
                            pressed -> 0.90f
                            selected -> 1.07f
                            else -> 1.0f
                        },
                        animationSpec = LocketMotion.fluidSpring(animationsEnabled),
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
                                interactionSource = interaction,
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
                                        .graphicsLayer {
                                            val s = iconScaleState.value
                                            scaleX = s
                                            scaleY = s
                                        }
                                )
                                androidx.compose.animation.AnimatedVisibility(
                                    visible = item.badgeCount > 0,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .offset(x = 2.dp, y = (-2).dp),
                                    enter = fadeIn(LocketMotion.smoothTween(150, animationsEnabled)) +
                                        scaleIn(initialScale = 0.5f, animationSpec = LocketMotion.snappySpring(animationsEnabled)),
                                    exit = fadeOut(LocketMotion.exitTween(100, animationsEnabled)) +
                                        scaleOut(targetScale = 0.5f, animationSpec = LocketMotion.exitTween(100, animationsEnabled))
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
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
}
