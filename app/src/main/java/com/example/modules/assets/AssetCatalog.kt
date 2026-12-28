package com.example.modules.assets

import androidx.compose.ui.graphics.Color
import com.example.core.util.PersianFormat
import java.math.BigDecimal
import java.math.RoundingMode

enum class AssetCategory(val labelFa: String) {
    GOLD("طلا و فلزات"),
    COIN("سکه"),
    CURRENCY("ارز"),
    CUSTOM("دلخواه")
}

data class TrackedAssetSpec(
    val key: String,
    val titleFa: String,
    val shortTitleFa: String,
    val unitFa: String,
    val category: AssetCategory,
    val tgjuKey: String?, // null for custom manual assets
    val accentColor: Color,
    val showOnHomeCard: Boolean = false,
    val decimalAllowed: Boolean = true,
    val symbolBadge: String = ""
)

object AssetCatalog {
    const val CUSTOM_KEY = "custom"

    val GOLD_18K = TrackedAssetSpec(
        key = "geram18",
        titleFa = "طلای ۱۸ عیار",
        shortTitleFa = "طلا ۱۸",
        unitFa = "گرم",
        category = AssetCategory.GOLD,
        tgjuKey = "geram18",
        accentColor = Color(0xFFD4A017),
        showOnHomeCard = true,
        decimalAllowed = true,
        symbolBadge = "۱۸k"
    )

    val GOLD_24K = TrackedAssetSpec(
        key = "geram24",
        titleFa = "طلای ۲۴ عیار",
        shortTitleFa = "طلا ۲۴",
        unitFa = "گرم",
        category = AssetCategory.GOLD,
        tgjuKey = "geram24",
        accentColor = Color(0xFFC89211),
        showOnHomeCard = false,
        decimalAllowed = true,
        symbolBadge = "۲۴k"
    )

    val COIN_EMAMI = TrackedAssetSpec(
        key = "sekee",
        titleFa = "سکه امامی",
        shortTitleFa = "امامی",
        unitFa = "عدد",
        category = AssetCategory.COIN,
        tgjuKey = "sekee",
        accentColor = Color(0xFFE09F1F),
        showOnHomeCard = true,
        decimalAllowed = false,
        symbolBadge = "س"
    )

    val COIN_BAHAR = TrackedAssetSpec(
        key = "sekeb",
        titleFa = "سکه بهار آزادی",
        shortTitleFa = "بهار آزادی",
        unitFa = "عدد",
        category = AssetCategory.COIN,
        tgjuKey = "sekeb",
        accentColor = Color(0xFFCA8A04),
        showOnHomeCard = false,
        decimalAllowed = false,
        symbolBadge = "ب"
    )

    val COIN_HALF = TrackedAssetSpec(
        key = "nim",
        titleFa = "نیم سکه",
        shortTitleFa = "نیم سکه",
        unitFa = "عدد",
        category = AssetCategory.COIN,
        tgjuKey = "nim",
        accentColor = Color(0xFFD97706),
        showOnHomeCard = true,
        decimalAllowed = false,
        symbolBadge = "½"
    )

    val COIN_QUARTER = TrackedAssetSpec(
        key = "rob",
        titleFa = "ربع سکه",
        shortTitleFa = "ربع سکه",
        unitFa = "عدد",
        category = AssetCategory.COIN,
        tgjuKey = "rob",
        accentColor = Color(0xFFB45309),
        showOnHomeCard = true,
        decimalAllowed = false,
        symbolBadge = "¼"
    )

    val COIN_GERAMI = TrackedAssetSpec(
        key = "gerami",
        titleFa = "سکه گرمی",
        shortTitleFa = "گرمی",
        unitFa = "عدد",
        category = AssetCategory.COIN,
        tgjuKey = "gerami",
        accentColor = Color(0xFF92400E),
        showOnHomeCard = false,
        decimalAllowed = false,
        symbolBadge = "گ"
    )

    val USD = TrackedAssetSpec(
        key = "price_dollar_rl",
        titleFa = "دلار آمریکا",
        shortTitleFa = "دلار",
        unitFa = "دلار",
        category = AssetCategory.CURRENCY,
        tgjuKey = "price_dollar_rl",
        accentColor = Color(0xFF10B981),
        showOnHomeCard = true,
        decimalAllowed = true,
        symbolBadge = "$"
    )

    val EUR = TrackedAssetSpec(
        key = "price_eur",
        titleFa = "یورو",
        shortTitleFa = "یورو",
        unitFa = "یورو",
        category = AssetCategory.CURRENCY,
        tgjuKey = "price_eur",
        accentColor = Color(0xFF3B82F6),
        showOnHomeCard = true,
        decimalAllowed = true,
        symbolBadge = "€"
    )

    val AED = TrackedAssetSpec(
        key = "price_aed",
        titleFa = "درهم امارات",
        shortTitleFa = "درهم",
        unitFa = "درهم",
        category = AssetCategory.CURRENCY,
        tgjuKey = "price_aed",
        accentColor = Color(0xFF06B6D4),
        showOnHomeCard = false,
        decimalAllowed = true,
        symbolBadge = "د"
    )

    val SILVER = TrackedAssetSpec(
        key = "silver_999",
        titleFa = "نقره ۹۹۹",
        shortTitleFa = "نقره",
        unitFa = "گرم",
        category = AssetCategory.GOLD,
        tgjuKey = "silver_999",
        accentColor = Color(0xFF64748B),
        showOnHomeCard = false,
        decimalAllowed = true,
        symbolBadge = "Ag"
    )

    val CUSTOM = TrackedAssetSpec(
        key = CUSTOM_KEY,
        titleFa = "دارایی دلخواه",
        shortTitleFa = "دلخواه",
        unitFa = "واحد",
        category = AssetCategory.CUSTOM,
        tgjuKey = null,
        accentColor = Color(0xFF8B5CF6),
        showOnHomeCard = false,
        decimalAllowed = true,
        symbolBadge = "★"
    )

    val TRACKED: List<TrackedAssetSpec> = listOf(
        GOLD_18K,
        USD,
        COIN_EMAMI,
        COIN_HALF,
        COIN_QUARTER,
        EUR,
        AED,
        COIN_BAHAR,
        COIN_GERAMI,
        GOLD_24K,
        SILVER
    )

    val HOME_RATES: List<TrackedAssetSpec> = listOf(
        GOLD_18K,
        USD,
        COIN_EMAMI,
        EUR,
        COIN_HALF,
        COIN_QUARTER
    )

    val ALL_FOR_PICKER: List<TrackedAssetSpec> = TRACKED + CUSTOM

    val TGJU_KEYS: Set<String> = TRACKED.mapNotNull { it.tgjuKey }.toSet()

    fun byKey(key: String): TrackedAssetSpec =
        ALL_FOR_PICKER.firstOrNull { it.key == key } ?: CUSTOM

    fun displayTitle(assetKey: String, customName: String): String {
        val cleanCustom = customName.trim()
        return if (cleanCustom.isNotEmpty()) cleanCustom else byKey(assetKey).titleFa
    }

    /** Formats a holding quantity cleanly in Persian digits without noisy trailing zeros. */
    fun formatQuantityFa(quantity: Double, unitFa: String): String {
        val numStr = if (!quantity.isFinite()) {
            "0"
        } else {
            val bd = BigDecimal.valueOf(quantity).setScale(4, RoundingMode.HALF_UP).stripTrailingZeros()
            bd.toPlainString().replace('.', '٫')
        }
        val persian = PersianFormat.toPersianDigits(numStr)
        return if (unitFa.isNotBlank()) "$persian $unitFa" else persian
    }

    /** Parses decimal quantity accepting Persian, Arabic, or Latin digits and decimal separators. */
    fun parseQuantityInput(raw: String): Double? {
        val normalized = PersianFormat.toLatinDigits(raw)
            .trim()
            .replace("٬", "")
            .replace(",", ".")
            .replace("٫", ".")
        if (normalized.isEmpty()) return null
        val value = normalized.toDoubleOrNull() ?: return null
        if (!value.isFinite() || value <= 0.0 || value > 1_000_000_000.0) return null
        return value
    }
}
