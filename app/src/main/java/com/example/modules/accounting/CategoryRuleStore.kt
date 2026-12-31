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
    val enabled: Boolean = true,
    val version: Long = 1L,
    val updatedAt: Long = 0L,
    val deleted: Boolean = false
)

object CategoryRuleStore {

    /** Parses ALL persisted rules including tombstones (for sync/backup/mutation). */
    fun parseAll(json: String): List<CategoryRule> {
        if (json.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { UUID.randomUUID().toString() }
                    val deleted = o.optBoolean("deleted", false)
                    val kw = o.optString("keyword").trim()
                    val catId = o.optString("categoryId").trim()
                    // Active rules require keyword & categoryId; tombstones may omit payload fields.
                    if (!deleted && (kw.isEmpty() || catId.isEmpty())) continue
                    add(
                        CategoryRule(
                            id = id,
                            keyword = kw,
                            categoryId = catId,
                            enabled = o.optBoolean("enabled", true),
                            version = o.optLong("version", 1L).coerceAtLeast(1L),
                            updatedAt = o.optLong("updatedAt", 0L),
                            deleted = deleted
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    /** Returns only active (non-deleted) rules for UI display and SMS matching. */
    fun parse(json: String): List<CategoryRule> =
        parseAll(json).filter { !it.deleted }

    fun encode(rules: List<CategoryRule>): String {
        val arr = JSONArray()
        rules.forEach { r ->
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("keyword", r.keyword.trim())
                    .put("categoryId", r.categoryId.trim())
                    .put("enabled", r.enabled)
                    .put("version", r.version.coerceAtLeast(1L))
                    .put("updatedAt", r.updatedAt)
                    .put("deleted", r.deleted)
            )
        }
        return arr.toString()
    }

    fun shouldAccept(existing: CategoryRule?, incoming: CategoryRule): Boolean {
        if (existing == null) return true
        if (incoming.version > existing.version) return true
        if (incoming.version < existing.version) return false
        if (incoming.deleted && !existing.deleted) return true
        if (!incoming.deleted && existing.deleted) return false
        return incoming.updatedAt > existing.updatedAt
    }

    fun mergeRule(existingRules: List<CategoryRule>, incoming: CategoryRule): List<CategoryRule> {
        val idx = existingRules.indexOfFirst { it.id == incoming.id }
        if (idx < 0) return listOf(incoming) + existingRules
        val cur = existingRules[idx]
        if (!shouldAccept(cur, incoming)) return existingRules
        return existingRules.toMutableList().apply { this[idx] = incoming }
    }

    /**
     * Returns the first enabled non-deleted rule whose normalized keyword is contained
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
            if (rule.deleted || !rule.enabled) return@firstOrNull false
            if (validCategoryIds != null && rule.categoryId !in validCategoryIds) return@firstOrNull false
            val needle = PersianFormat.searchKey(rule.keyword)
            needle.isNotEmpty() && haystack.contains(needle)
        }?.categoryId
    }
}
