package com.example.modules.assets

import com.example.core.data.MarketRateEntity
import com.example.core.util.AppError
import com.example.core.util.AppResult
import com.example.core.util.PersianFormat
import com.example.core.util.SafeLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fetches live gold, coin, and foreign-currency rates from TGJU (tgju.org).
 *
 * Endpoints (strict HTTPS allowlist, read-only public JSON feeds, no credentials sent):
 * - Primary:  https://call1.tgju.org/ajax.json
 * - Fallback: https://call2.tgju.org/ajax.json
 *
 * All returned domestic TGJU values are in Iranian Rials (`rl`).
 * If a key is missing, non-numeric, or <= 0 it is omitted — this client NEVER invents a price.
 */
object TgjuRateClient {
    const val PRIMARY_URL = "https://call1.tgju.org/ajax.json"
    const val FALLBACK_URL = "https://call2.tgju.org/ajax.json"

    private val ALLOWED_HOSTS = setOf("call1.tgju.org", "call2.tgju.org")
    private val ENDPOINTS = listOf(PRIMARY_URL, FALLBACK_URL)

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024 // 4 MiB hard cap
    private const val MAX_PRICE_RIAL = Long.MAX_VALUE / 1_000L

    /** Fetches current rates using the allowlisted HTTPS TGJU endpoints. */
    suspend fun fetchRates(
        fetchedAtMillis: Long = System.currentTimeMillis(),
        httpGet: (String) -> AppResult<String> = ::defaultHttpsGet
    ): AppResult<List<MarketRateEntity>> = withContext(Dispatchers.IO) {
        var lastError: AppError = AppError.NetworkOffline
        for (endpoint in ENDPOINTS) {
            when (val res = httpGet(endpoint)) {
                is AppResult.Ok -> {
                    val parsed = parseTgjuJson(res.value, fetchedAtMillis)
                    if (parsed.isNotEmpty()) return@withContext AppResult.Ok(parsed)
                    lastError = AppError.ServerUnavailable
                }
                is AppResult.Err -> {
                    lastError = res.error
                }
            }
        }
        AppResult.Err(lastError)
    }

    /**
     * Parses TGJU `ajax.json` payload into exact-Rial [MarketRateEntity] rows.
     * Accepts either `{ "current": { ... } }` or a flat `{ "<symbol>": { "p": ... } }` object.
     */
    fun parseTgjuJson(
        rawJson: String,
        fetchedAtMillis: Long,
        wantedKeys: Set<String> = AssetCatalog.TGJU_KEYS
    ): List<MarketRateEntity> {
        if (rawJson.isBlank()) return emptyList()
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
        val current = root.optJSONObject("current") ?: root
        val results = mutableListOf<MarketRateEntity>()

        for (key in wantedKeys) {
            val obj = current.optJSONObject(key) ?: continue
            val priceRial = parsePriceRial(obj.opt("p")) ?: continue
            val (direction, signedPct) = parseChange(obj.opt("dp"), obj.optString("dt", ""))
            val sourceTime = sanitizeSourceTime(obj.optString("t", ""))
            results.add(
                MarketRateEntity(
                    assetKey = key,
                    priceRial = priceRial,
                    changePercent = signedPct,
                    changeDirection = direction,
                    sourceTimeText = sourceTime,
                    fetchedAt = fetchedAtMillis
                )
            )
        }
        return results
    }

    private fun parsePriceRial(raw: Any?): Long? {
        if (raw == null || raw == JSONObject.NULL) return null
        val cleaned = PersianFormat.toLatinDigits(raw.toString())
            .trim()
            .replace(",", "")
            .replace("٬", "")
            .replace(" ", "")
        if (cleaned.isEmpty()) return null
        // Reject scientific notation or negative values; TGJU domestic prices are integer Rials.
        val value = if (cleaned.contains('.')) {
            val asDouble = cleaned.toDoubleOrNull() ?: return null
            if (!asDouble.isFinite() || asDouble <= 0.0 || asDouble > MAX_PRICE_RIAL.toDouble()) return null
            kotlin.math.round(asDouble).toLong()
        } else {
            cleaned.toLongOrNull() ?: return null
        }
        return value.takeIf { it in 1L..MAX_PRICE_RIAL }
    }

    private fun parseChange(rawDp: Any?, rawDt: String): Pair<String, Double?> {
        val dt = rawDt.trim().lowercase()
        val pctAbs = rawDp
            ?.takeIf { it != JSONObject.NULL }
            ?.toString()
            ?.let { PersianFormat.toLatinDigits(it) }
            ?.replace("%", "")
            ?.replace("٪", "")
            ?.replace(",", "")
            ?.trim()
            ?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && kotlin.math.abs(it) <= 1_000.0 }

        val dir = when {
            dt == "high" || dt == "up" -> "UP"
            dt == "low" || dt == "down" -> "DOWN"
            pctAbs != null && pctAbs > 0.0 -> "UP"
            pctAbs != null && pctAbs < 0.0 -> "DOWN"
            else -> "FLAT"
        }
        val signedPct = pctAbs?.let {
            val mag = kotlin.math.abs(it)
            when (dir) {
                "UP" -> mag
                "DOWN" -> -mag
                else -> 0.0
            }
        }
        return dir to signedPct
    }

    private fun sanitizeSourceTime(raw: String): String {
        val stripped = raw.replace(Regex("<[^>]*>"), "").trim()
        return stripped.take(40)
    }

    private fun defaultHttpsGet(urlStr: String): AppResult<String> {
        val url = runCatching { URL(urlStr) }.getOrNull() ?: return AppResult.Err(AppError.Validation("نشانی نامعتبر"))
        if (!url.protocol.equals("https", ignoreCase = true) || url.host.lowercase() !in ALLOWED_HOSTS) {
            return AppResult.Err(AppError.Validation("نشانی غیرمجاز"))
        }
        var conn: HttpURLConnection? = null
        return try {
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                useCaches = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "LocketAndroid/1.0")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                return AppResult.Err(if (code == 429) AppError.RateLimited else AppError.ServerUnavailable)
            }
            val body = conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    total += n
                    if (total > MAX_RESPONSE_BYTES) {
                        return AppResult.Err(AppError.ServerUnavailable)
                    }
                    out.write(buf, 0, n)
                }
                out.toString(Charsets.UTF_8.name())
            }
            AppResult.Ok(body)
        } catch (t: Throwable) {
            SafeLogger.w("TgjuClient", "Rate fetch failed: ${t.javaClass.simpleName}")
            AppResult.Err(AppError.NetworkOffline)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }
}
