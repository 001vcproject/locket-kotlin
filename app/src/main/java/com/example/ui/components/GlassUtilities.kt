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

internal fun isLikelyEmulator(): Boolean {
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
