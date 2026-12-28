package com.example.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Refined Obsidian Liquid Glass palette for Locket.
 * Uses true low-alpha frosted white layers over a deep obsidian-indigo ambient canvas
 * so glass cards gleam cleanly without muddy gray elevation smears.
 */
object LocketColors {
    // Deep obsidian ambient canvas (Dark)
    val MidnightVoid = Color(0xFF07090F)
    val DeepSlate = Color(0xFF0B0F1A)
    val IndigoAbyss = Color(0xFF101626)

    // True frosted translucent glass surfaces (Dark)
    val GlassDarkBase = Color(0x14FFFFFF)
    val GlassDarkElevated = Color(0x1FFFFFFF)
    val GlassDarkDock = Color(0xF00D1322)
    val GlassDarkBorder = Color(0x30FFFFFF)
    val GlassDarkBorderSubtle = Color(0x14FFFFFF)
    val GlassDarkHighlight = Color(0x45FFFFFF)
    val GlassDarkShadow = Color(0x66000000)

    // Hero flagship card gradient (Dark)
    val HeroDarkStart = Color(0xFF1B3364)
    val HeroDarkEnd = Color(0xFF0F1930)

    // Crisp frost-pearl canvas (Light)
    val PearlMist = Color(0xFFF4F6FA)
    val SnowCanvas = Color(0xFFECF1F8)
    val GlassLightBase = Color(0xF5FFFFFF)
    val GlassLightElevated = Color(0xFFFFFFFF)
    val GlassLightDock = Color(0xF5FFFFFF)
    val GlassLightBorder = Color(0x1F0F172A)
    val GlassLightBorderSubtle = Color(0x120F172A)
    val GlassLightHighlight = Color(0xFFFFFFFF)
    val GlassLightShadow = Color(0x180F172A)

    // Hero flagship card gradient (Light)
    val HeroLightStart = Color(0xFF2563EB)
    val HeroLightEnd = Color(0xFF1D4ED8)

    // Signature luminous accents
    val SapphirePulse = Color(0xFF3B82F6)
    val RoyalBlue = Color(0xFF2563EB)
    val LiquidCyan = Color(0xFF38BDF8)
    val ElectricSky = Color(0xFF60A5FA)
    val AuroraMint = Color(0xFF10B981)
    val SolarAmber = Color(0xFFF59E0B)
    val CoralRose = Color(0xFFF43F5E)
    val IrisViolet = Color(0xFF7C3AED)

    // Semantic financial tokens (WCAG AA >= 4.5:1 on their respective surfaces)
    val DepositGreenDark = Color(0xFF34D399)
    val DepositGreenLight = Color(0xFF047857)
    val WithdrawRedDark = Color(0xFFFB7185)
    val WithdrawRedLight = Color(0xFFBE123C)
    val WarningAmberLight = Color(0xFFB45309)
    val ErrorDarkFill = Color(0xFFBE123C)

    // M-10: theme-specific accent *text/icon* tokens meeting WCAG AA
    // 4.5:1 on their theme's surface. The luminous accents above
    // (SolarAmber 2.15:1, AuroraMint 2.54:1, LiquidCyan 2.14:1 on white)
    // are only for decorative fills/orbs, never for text on light.
    val AmberTextLight = Color(0xFFB45309) // 5.02:1 on white
    val AmberTextDark = Color(0xFFF59E0B) // 9.27:1 on MidnightVoid
    val MintTextLight = Color(0xFF047857) // 5.48:1 on white
    val MintTextDark = Color(0xFF34D399) // 10.35:1 on MidnightVoid
    val CyanTextLight = Color(0xFF0369A1) // 5.93:1 on white
    val CyanTextDark = Color(0xFF38BDF8) // 9.29:1 on MidnightVoid
    val VioletTextLight = Color(0xFF6D28D9) // 7.10:1 on white
    val VioletTextDark = Color(0xFFA78BFA) // 7.31:1 on MidnightVoid
    val PrimaryDark = Color(0xFF60A5FA) // 7.83:1 on MidnightVoid (was 3.85:1)
    val OnPrimaryDark = Color(0xFF0B1220) // 7.36:1 on PrimaryDark
    val ErrorTextDark = Color(0xFFFB7185) // 7.40:1 on MidnightVoid (was 3.17:1)
    val OnErrorDark = Color(0xFF4C0519) // 5.81:1 on ErrorTextDark

    // High-contrast text tokens
    val TextOnDark = Color(0xFFF8FAFC)
    val TextOnDarkMuted = Color(0xFF94A3B8)
    val TextOnLight = Color(0xFF0F172A)
    val TextOnLightMuted = Color(0xFF475569)
}
