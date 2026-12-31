package com.example.modules.accounting

import com.example.core.util.PersianFormat
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Zero-AI, device-local smart category rule saved by the user.
 * Example: keyword "اسنپ" -> Transport category ID.
 * Applied to future SMS imports before default keyword heuristics.
 */
data class CategoryRule(
    val id: String = UUID.randomUUID().toString(),
    val keyword: String,
    val categoryId: String,
    val enabled: Boolean = true
)

object CategoryRuleStore {

    fun parse(json: String): List<CategoryRule> {
        if (json.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val kw = o.optString("keyword").trim()
                    val catId = o.optString("categoryId").trim()
                    if (kw.isEmpty() || catId.isEmpty()) continue
                    add(
                        CategoryRule(
                            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                            keyword = kw,
                            categoryId = catId,
                            enabled = o.optBoolean("enabled", true)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun encode(rules: List<CategoryRule>): String {
        val arr = JSONArray()
        rules.forEach { r ->
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("keyword", r.keyword.trim())
                    .put("categoryId", r.categoryId.trim())
                    .put("enabled", r.enabled)
            )
        }
        return arr.toString()
    }

    /**
     * Returns the first enabled rule whose normalized keyword is contained
     * in the transaction's merchant, reason, channel, or type text.
     */
    fun matchCategoryId(
        rules: List<CategoryRule>,
        merchant: String,
        reason: String = "",
        channel: String = "",
        txType: String = "",
        validCategoryIds: Set<String>? = null
    ): String? {
        if (rules.isEmpty()) return null
        val haystack = PersianFormat.searchKey("$merchant $reason $channel $txType")
        if (haystack.isEmpty()) return null
        return rules.firstOrNull { rule ->
            if (!rule.enabled) return@firstOrNull false
            if (validCategoryIds != null && rule.categoryId !in validCategoryIds) return@firstOrNull false
            val needle = PersianFormat.searchKey(rule.keyword)
            needle.isNotEmpty() && haystack.contains(needle)
        }?.categoryId
    }
}
