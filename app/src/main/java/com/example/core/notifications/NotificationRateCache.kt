package com.example.core.notifications

import android.content.Context
import androidx.core.content.edit
import com.example.core.data.MarketRateEntity
import com.example.core.util.JalaliCalendar
import com.example.core.util.Money
import com.example.core.util.PersianFormat
import com.example.modules.assets.AssetCatalog
import com.example.modules.assets.MarketRatesRepository
import com.example.modules.assets.TrackedAssetSpec
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

/**
 * Device-local cache of PUBLIC TGJU market rates solely for rendering the
 * shade-only persistent notification even when the encrypted Room database is
 * closed (e.g. cold start / locked device).
 *
 * Privacy guarantee: ONLY public market rate rows are ever written here —
 * NEVER personal balances, holdings, account totals, or bank SMS details.
 */
object NotificationRateCache {
    private const val PREFS_NAME = "locket_public_rates_cache"
    private const val KEY_RATES_JSON = "rates_json_v1"
    private const val KEY_LAST_ATTEMPT_AT = "last_attempt_at_v1"

    fun saveRates(context: Context, rates: List<MarketRateEntity>) {
        if (rates.isEmpty()) return
        // Merge, never replace wholesale: a refresh may legitimately carry
        // only the accepted subset (partial TGJU payload / implausible-jump
        // filtering), and replacing the cache would blank the other
        // selected rate even though its last known price is still in the
        // encrypted DB. Per key, the newest fetchedAt wins so hydrating
        // older DB rows can never overwrite a fresher cached rate.
        val merged = loadRates(context).toMutableMap()
        var changed = false
        rates.forEach { r ->
            if (r.assetKey.isBlank() || r.priceRial <= 0L) return@forEach
            val existing = merged[r.assetKey]
            if (existing == null || r.fetchedAt >= existing.fetchedAt) {
                merged[r.assetKey] = r
                changed = true
            }
        }
        if (!changed) return
        val arr = JSONArray()
        merged.values.sortedBy { it.assetKey }.forEach { r ->
            arr.put(
                JSONObject()
                    .put("assetKey", r.assetKey)
                    .put("priceRial", r.priceRial)
                    .put("changePercent", r.changePercent ?: JSONObject.NULL)
                    .put("changeDirection", r.changeDirection)
                    .put("sourceTimeText", r.sourceTimeText)
                    .put("fetchedAt", r.fetchedAt)
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            putString(KEY_RATES_JSON, arr.toString())
        }
    }

    fun loadRates(context: Context): Map<String, MarketRateEntity> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_RATES_JSON, null)
            .orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val arr = JSONArray(raw)
            buildMap {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val key = o.optString("assetKey").ifBlank { continue }
                    val price = o.optLong("priceRial", 0L)
                    if (price <= 0L) continue
                    val pct = if (o.isNull("changePercent")) null else o.optDouble("changePercent")
                        .takeIf { it.isFinite() }
                    put(
                        key,
                        MarketRateEntity(
                            assetKey = key,
                            priceRial = price,
                            changePercent = pct,
                            changeDirection = o.optString("changeDirection", "FLAT"),
                            sourceTimeText = o.optString("sourceTimeText"),
                            fetchedAt = o.optLong("fetchedAt", 0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun getLastAttemptAt(context: Context): Long =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_ATTEMPT_AT, 0L)

    fun setLastAttemptAt(context: Context, epochMillis: Long) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            putLong(KEY_LAST_ATTEMPT_AT, epochMillis)
        }
    }

    fun getLatestFetchedAt(context: Context): Long? =
        loadRates(context).values.maxOfOrNull { it.fetchedAt }?.takeIf { it > 0L }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            clear()
        }
    }
}

enum class RateChangeKind { UP, DOWN, FLAT }

data class PersistentRateSlot(
    val spec: TrackedAssetSpec,
    val priceText: String,
    val priceLtrText: String,
    val unitText: String,
    val changeText: String,
    val changeKind: RateChangeKind,
    val hasData: Boolean,
    val isStale: Boolean,
    val fetchedAt: Long?
)

data class PersistentNotificationModel(
    val titleFa: String,
    val first: PersistentRateSlot,
    val second: PersistentRateSlot,
    val updatedTimeFa: String,
    val compactTimeFa: String,
    val isStale: Boolean,
    val hasAnyRate: Boolean,
    val plainFallbackText: String
)

object PersistentNotificationFormatter {

    /**
     * Validates the two selected notification asset keys against TGJU-backed
     * assets in [AssetCatalog.TRACKED]. Defaults to USD and 18k Gold, and
     * prevents both slots from showing the exact same asset.
     */
    fun resolveRateKeys(firstRaw: String?, secondRaw: String?): Pair<String, String> {
        val validKeys = AssetCatalog.TRACKED.map { it.key }.toSet()
        val first = firstRaw?.takeIf { it in validKeys } ?: AssetCatalog.USD.key
        val defaultSecond = if (first == AssetCatalog.GOLD_18K.key) AssetCatalog.USD.key else AssetCatalog.GOLD_18K.key
        val secondCandidate = secondRaw?.takeIf { it in validKeys } ?: defaultSecond
        val second = if (secondCandidate == first) defaultSecond else secondCandidate
        return first to second
    }

    fun buildModel(
        titleFa: String,
        rateKey1: String?,
        rateKey2: String?,
        cachedRates: Map<String, MarketRateEntity>,
        nowMillis: Long = System.currentTimeMillis()
    ): PersistentNotificationModel {
        val (k1, k2) = resolveRateKeys(rateKey1, rateKey2)
        val slot1 = buildSlot(AssetCatalog.byKey(k1), cachedRates[k1], nowMillis)
        val slot2 = buildSlot(AssetCatalog.byKey(k2), cachedRates[k2], nowMillis)

        val timestamps = listOfNotNull(slot1.fetchedAt, slot2.fetchedAt).filter { it > 0L }
        val oldestTs = timestamps.minOrNull()
        val newestTs = timestamps.maxOrNull()
        val hasAny = slot1.hasData || slot2.hasData
        val anyStale = when {
            !hasAny -> false
            oldestTs != null -> (nowMillis - oldestTs) > MarketRatesRepository.STALE_THRESHOLD_MS
            else -> slot1.isStale || slot2.isStale
        }

        val updatedTime = when {
            !hasAny || newestTs == null -> "در انتظار دریافت"
            anyStale -> "قدیمی • ${JalaliCalendar.relativeDayLabel(newestTs, nowMillis)} ${JalaliCalendar.formatTime(newestTs)}"
            else -> "${JalaliCalendar.relativeDayLabel(newestTs, nowMillis)} ${JalaliCalendar.formatTime(newestTs)}"
        }

        val compactTime = when {
            !hasAny || newestTs == null -> ""
            anyStale -> "قدیمی • ${JalaliCalendar.formatTime(newestTs)}"
            else -> JalaliCalendar.formatTime(newestTs)
        }

        val fallback = buildPlainFallbackText(slot1, slot2, anyStale, newestTs, nowMillis)

        return PersistentNotificationModel(
            titleFa = titleFa,
            first = slot1,
            second = slot2,
            updatedTimeFa = updatedTime,
            compactTimeFa = compactTime,
            isStale = anyStale,
            hasAnyRate = hasAny,
            plainFallbackText = fallback
        )
    }

    private fun buildSlot(
        spec: TrackedAssetSpec,
        rate: MarketRateEntity?,
        nowMillis: Long
    ): PersistentRateSlot {
        if (rate == null || rate.priceRial <= 0L) {
            return PersistentRateSlot(
                spec = spec,
                priceText = "—",
                priceLtrText = "\u200E—\u200E",
                unitText = "تومان",
                changeText = "",
                changeKind = RateChangeKind.FLAT,
                hasData = false,
                isStale = false,
                fetchedAt = null
            )
        }
        val toman = Money.rialToToman(rate.priceRial)
        val formattedLatin = formatLtrNumber(toman)
        val pct = rate.changePercent
        val (changeText, changeKind) = if (pct != null && abs(pct) >= 0.01) {
            val pctStr = String.format(Locale.US, "%.1f", abs(pct))
            when (rate.changeDirection) {
                "UP" -> "\u200E▲ $pctStr%\u200E" to RateChangeKind.UP
                "DOWN" -> "\u200E▼ $pctStr%\u200E" to RateChangeKind.DOWN
                else -> "\u200E$pctStr%\u200E" to RateChangeKind.FLAT
            }
        } else {
            "" to RateChangeKind.FLAT
        }
        val stale = MarketRatesRepository.isItemStale(rate, nowMillis)
        return PersistentRateSlot(
            spec = spec,
            priceText = formattedLatin,
            priceLtrText = "\u200E$formattedLatin\u200E",
            unitText = "تومان",
            changeText = changeText,
            changeKind = changeKind,
            hasData = true,
            isStale = stale,
            fetchedAt = rate.fetchedAt.takeIf { it > 0L }
        )
    }

    /** Formats an integer cleanly with LTR ASCII digits & commas for strict LTR numbers in RTL UI. */
    fun formatLtrNumber(value: Long): String =
        String.format(Locale.US, "%,d", value)

    private fun buildPlainFallbackText(
        first: PersistentRateSlot,
        second: PersistentRateSlot,
        isStale: Boolean,
        newestTs: Long?,
        nowMillis: Long
    ): String {
        val parts = listOf(first, second).map { slot ->
            if (slot.hasData) "${slot.spec.shortTitleFa}: ${slot.priceLtrText}"
            else "${slot.spec.shortTitleFa}: —"
        }
        val joined = parts.joinToString("  |  ")
        return when {
            newestTs == null -> joined
            isStale -> "$joined • قدیمی (${PersianFormat.toPersianDigits(JalaliCalendar.formatTime(newestTs))})"
            else -> "$joined • ${JalaliCalendar.relativeDayLabel(newestTs, nowMillis)} ${JalaliCalendar.formatTime(newestTs)}"
        }
    }
}
