package com.example.ui.theme

import android.app.Activity
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

/** True when system animations are enabled (animator_duration_scale > 0). */
val LocalAnimationsEnabled = staticCompositionLocalOf { true }

/** Semantic tokens for Locket's frosted obsidian/pearl liquid glass surfaces. */
data class LocketGlassTokens(
    val isDark: Boolean,
    val glassSurface: Color,
    val glassElevated: Color,
    val glassDock: Color,
    val glassBorder: Color,
    val glassBorderSubtle: Color,
    val specularHighlight: Color,
    val shadowColor: Color,
    val canvasTop: Color,
    val canvasMid: Color,
    val canvasBottom: Color,
    val orbPrimary: Color,
    val orbSecondary: Color,
    val orbTertiary: Color,
    val heroStart: Color,
    val heroEnd: Color,
    val depositColor: Color,
    val withdrawColor: Color,
    val warningColor: Color,
    val accentText: Color = LocketColors.PrimaryDark,
    // M-10: AA-contrast accent text/icon colors for this theme.
    val amberText: Color = LocketColors.AmberTextDark,
    val mintText: Color = LocketColors.MintTextDark,
    val cyanText: Color = LocketColors.CyanTextDark,
    val violetText: Color = LocketColors.VioletTextDark
)

val LocalLocketGlass = staticCompositionLocalOf {
    LocketGlassTokens(
        isDark = true,
        glassSurface = LocketColors.GlassDarkBase,
        glassElevated = LocketColors.GlassDarkElevated,
        glassDock = LocketColors.GlassDarkDock,
        glassBorder = LocketColors.GlassDarkBorder,
        glassBorderSubtle = LocketColors.GlassDarkBorderSubtle,
        specularHighlight = LocketColors.GlassDarkHighlight,
        shadowColor = LocketColors.GlassDarkShadow,
        canvasTop = LocketColors.MidnightVoid,
        canvasMid = LocketColors.DeepSlate,
        canvasBottom = LocketColors.IndigoAbyss,
        orbPrimary = LocketColors.SapphirePulse.copy(alpha = 0.08f),
        orbSecondary = LocketColors.IrisViolet.copy(alpha = 0.04f),
        orbTertiary = Color.Transparent,
        heroStart = LocketColors.HeroDarkStart,
        heroEnd = LocketColors.HeroDarkEnd,
        depositColor = LocketColors.DepositGreenDark,
        withdrawColor = LocketColors.WithdrawRedDark,
        warningColor = LocketColors.AmberTextDark,
        accentText = LocketColors.PrimaryDark,
        amberText = LocketColors.AmberTextDark,
        mintText = LocketColors.MintTextDark,
        cyanText = LocketColors.CyanTextDark,
        violetText = LocketColors.VioletTextDark
    )
}

/** Shared physical fluid spring and timing specs inspired by iOS 27 spatial motion. */
object LocketMotion {
    /** Crisp, silk-smooth exponential deceleration curve (no mushy tail). */
    val FluidEase = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)

    /** Quick exit curve for outgoing content. */
    val QuickExitEase = CubicBezierEasing(0.4f, 0.0f, 1.0f, 1.0f)

    fun <T> fluidSpring(enabled: Boolean = true): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (enabled) spring(dampingRatio = 0.86f, stiffness = 360f) else snap()

    fun <T> pillSlideSpring(enabled: Boolean = true): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (enabled) spring(dampingRatio = 0.84f, stiffness = 480f) else snap()

    fun <T> bouncySpring(enabled: Boolean = true): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (enabled) spring(dampingRatio = 0.72f, stiffness = 430f) else snap()

    fun <T> snappySpring(enabled: Boolean = true): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (enabled) spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 640f) else snap()

    /** Slightly weighted spring tuned for the interactive bank card deck. */
    fun <T> deckSpring(enabled: Boolean = true): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (enabled) spring(dampingRatio = 0.84f, stiffness = 310f) else snap()

    /** Subtle tactile press feedback spring (GPU scale/translate only). */
    fun <T> pressSpring(enabled: Boolean = true): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (enabled) spring(dampingRatio = 0.78f, stiffness = 660f) else snap()

    /** Smooth placement spec for LazyColumn animateItem(). */
    fun listPlacementSpring(enabled: Boolean = true): androidx.compose.animation.core.FiniteAnimationSpec<IntOffset> =
        if (enabled) spring(dampingRatio = 0.88f, stiffness = 380f) else snap()

    fun slideOffsetSpring(enabled: Boolean = true): androidx.compose.animation.core.FiniteAnimationSpec<IntOffset> =
        if (enabled) spring(dampingRatio = 0.88f, stiffness = 460f) else snap()

    fun <T> smoothTween(durationMs: Int = 200, enabled: Boolean = true): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (enabled) tween(durationMillis = durationMs, easing = FluidEase) else snap()

    fun <T> exitTween(durationMs: Int = 125, enabled: Boolean = true): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (enabled) tween(durationMillis = durationMs, easing = QuickExitEase) else snap()
}

internal val LocketDarkScheme = darkColorScheme(
    // M-10: RoyalBlue on the dark canvas was 3.85:1 and ErrorDarkFill
    // 3.17:1. Primary/error are now light enough for text on dark, with
    // dark on-colors so filled buttons stay readable.
    primary = LocketColors.PrimaryDark,
    onPrimary = LocketColors.OnPrimaryDark,
    primaryContainer = Color(0xFF1A2B4D),
    onPrimaryContainer = Color(0xFFDCEBFF),
    secondary = LocketColors.PrimaryDark,
    onSecondary = LocketColors.OnPrimaryDark,
    secondaryContainer = Color(0xFF1A2F56),
    onSecondaryContainer = Color(0xFFDCEBFF),
    tertiary = LocketColors.VioletTextDark,
    onTertiary = LocketColors.OnPrimaryDark,
    // Every remaining M3 role is set explicitly: unset roles fell back to
    // the baseline purple scheme, so dialogs/menus/snackbars (surface
    // containers, inverse, error container) clashed with the obsidian
    // canvas and could put baseline-purple text on it.
    tertiaryContainer = Color(0xFF2A2145),
    onTertiaryContainer = Color(0xFFE4DEFF),
    error = LocketColors.ErrorTextDark,
    onError = LocketColors.OnErrorDark,
    errorContainer = Color(0xFF4C1122),
    onErrorContainer = Color(0xFFFFD9E0),
    background = LocketColors.MidnightVoid,
    onBackground = LocketColors.TextOnDark,
    surface = LocketColors.DeepSlate,
    onSurface = LocketColors.TextOnDark,
    surfaceVariant = Color(0xFF161D2E),
    onSurfaceVariant = LocketColors.TextOnDarkMuted,
    surfaceTint = LocketColors.PrimaryDark,
    inverseSurface = Color(0xFFE2E8F0),
    inverseOnSurface = Color(0xFF0F172A),
    inversePrimary = LocketColors.RoyalBlue,
    outline = Color(0xFF475569),
    outlineVariant = Color(0xFF26314A),
    scrim = Color.Black,
    surfaceBright = Color(0xFF1C2536),
    surfaceDim = LocketColors.MidnightVoid,
    surfaceContainerLowest = Color(0xFF080B11),
    surfaceContainerLow = Color(0xFF10151F),
    surfaceContainer = Color(0xFF131822),
    surfaceContainerHigh = Color(0xFF1A2130),
    surfaceContainerHighest = Color(0xFF212B3F)
)

internal val LocketLightScheme = lightColorScheme(
    primary = LocketColors.RoyalBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = LocketColors.RoyalBlue,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0ECFF),
    onSecondaryContainer = Color(0xFF1E3A8A),
    tertiary = LocketColors.IrisViolet,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFEDE9FE),
    onTertiaryContainer = Color(0xFF4C1D95),
    error = LocketColors.WithdrawRedLight,
    onError = Color.White,
    errorContainer = Color(0xFFFFE4E6),
    onErrorContainer = Color(0xFF881337),
    background = LocketColors.PearlMist,
    onBackground = LocketColors.TextOnLight,
    surface = Color.White,
    onSurface = LocketColors.TextOnLight,
    surfaceVariant = LocketColors.SnowCanvas,
    onSurfaceVariant = LocketColors.TextOnLightMuted,
    surfaceTint = LocketColors.RoyalBlue,
    inverseSurface = Color(0xFF1E293B),
    inverseOnSurface = Color(0xFFF1F5F9),
    inversePrimary = LocketColors.ElectricSky,
    outline = Color(0xFF64748B),
    outlineVariant = Color(0xFFCBD5E1),
    scrim = Color.Black,
    surfaceBright = Color.White,
    surfaceDim = Color(0xFFE2E8F0),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF8FAFC),
    surfaceContainer = Color(0xFFF1F5F9),
    surfaceContainerHigh = Color(0xFFE9EEF5),
    surfaceContainerHighest = Color(0xFFE2E8F0)
)

private val LocketShapes = Shapes(
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(22.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(34.dp)
)

@Composable
fun LocketTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val scheme = if (darkTheme) LocketDarkScheme else LocketLightScheme
    val glassTokens = androidx.compose.runtime.remember(darkTheme) {
        if (darkTheme) {
            LocketGlassTokens(
                isDark = true,
                glassSurface = LocketColors.GlassDarkBase,
                glassElevated = LocketColors.GlassDarkElevated,
                glassDock = LocketColors.GlassDarkDock,
                glassBorder = LocketColors.GlassDarkBorder,
                glassBorderSubtle = LocketColors.GlassDarkBorderSubtle,
                specularHighlight = LocketColors.GlassDarkHighlight,
                shadowColor = LocketColors.GlassDarkShadow,
                canvasTop = LocketColors.MidnightVoid,
                canvasMid = LocketColors.DeepSlate,
                canvasBottom = LocketColors.IndigoAbyss,
                orbPrimary = LocketColors.SapphirePulse.copy(alpha = 0.08f),
                orbSecondary = LocketColors.IrisViolet.copy(alpha = 0.04f),
                orbTertiary = Color.Transparent,
                heroStart = LocketColors.HeroDarkStart,
                heroEnd = LocketColors.HeroDarkEnd,
                depositColor = LocketColors.DepositGreenDark,
                withdrawColor = LocketColors.WithdrawRedDark,
                warningColor = LocketColors.AmberTextDark,
                accentText = LocketColors.PrimaryDark
            )
        } else {
            LocketGlassTokens(
                isDark = false,
                glassSurface = LocketColors.GlassLightBase,
                glassElevated = LocketColors.GlassLightElevated,
                glassDock = LocketColors.GlassLightDock,
                glassBorder = LocketColors.GlassLightBorder,
                glassBorderSubtle = LocketColors.GlassLightBorderSubtle,
                specularHighlight = LocketColors.GlassLightHighlight,
                shadowColor = LocketColors.GlassLightShadow,
                canvasTop = LocketColors.PearlMist,
                canvasMid = LocketColors.PearlMist,
                canvasBottom = LocketColors.SnowCanvas,
                orbPrimary = LocketColors.RoyalBlue.copy(alpha = 0.045f),
                orbSecondary = Color.Transparent,
                orbTertiary = Color.Transparent,
                heroStart = LocketColors.HeroLightStart,
                heroEnd = LocketColors.HeroLightEnd,
                depositColor = LocketColors.DepositGreenLight,
                withdrawColor = LocketColors.WithdrawRedLight,
                warningColor = LocketColors.WarningAmberLight,
                accentText = LocketColors.RoyalBlue,
                amberText = LocketColors.AmberTextLight,
                mintText = LocketColors.MintTextLight,
                cyanText = LocketColors.CyanTextLight,
                violetText = LocketColors.VioletTextLight
            )
        }
    }

    // Ensure system status & navigation bar icons stay crisp in both dark and light themes
    val view = LocalView.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var animationsEnabled by androidx.compose.runtime.remember(view) {
        androidx.compose.runtime.mutableStateOf(
            if (view.isInEditMode) true
            else runCatching {
                android.provider.Settings.Global.getFloat(
                    view.context.contentResolver,
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f
                ) > 0f
            }.getOrDefault(true)
        )
    }
    if (!view.isInEditMode) {
        androidx.compose.runtime.DisposableEffect(view, lifecycleOwner) {
            val resolver = view.context.contentResolver
            val readScale = {
                runCatching {
                    android.provider.Settings.Global.getFloat(
                        resolver,
                        android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                        1f
                    ) > 0f
                }.getOrDefault(true)
            }
            val observer = object : android.database.ContentObserver(
                android.os.Handler(android.os.Looper.getMainLooper())
            ) {
                override fun onChange(selfChange: Boolean) {
                    animationsEnabled = readScale()
                }
            }
            val lifecycleObserver = androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                    animationsEnabled = readScale()
                }
            }
            runCatching {
                resolver.registerContentObserver(
                    android.provider.Settings.Global.getUriFor(
                        android.provider.Settings.Global.ANIMATOR_DURATION_SCALE
                    ),
                    false,
                    observer
                )
            }
            lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
            onDispose {
                runCatching { resolver.unregisterContentObserver(observer) }
                lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            }
        }
    }
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !darkTheme
            controller.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    // Force strict Persian RTL layout direction, Vazirmatn text style, and crisp default content color across the entire app
    CompositionLocalProvider(
        LocalLayoutDirection provides LayoutDirection.Rtl,
        LocalLocketGlass provides glassTokens,
        LocalAnimationsEnabled provides animationsEnabled,
        LocalContentColor provides scheme.onBackground,
        androidx.compose.material3.LocalTextStyle provides LocketTypography.bodyMedium
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = LocketTypography,
            shapes = LocketShapes,
            content = content
        )
    }
}
