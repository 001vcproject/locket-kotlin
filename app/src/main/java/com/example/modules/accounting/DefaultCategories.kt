package com.example.modules.accounting

import com.example.core.data.CategoryEntity
import com.example.core.data.SuggestionRuleEntity
import com.example.core.util.PersianFormat

/**
 * Category kind stored on [CategoryEntity.kind]. This is deliberately a
 * different vocabulary from a transaction's direction (`IN`/`OUT`/`NEUTRAL`
 * on BankTransactionEntity.direction): comparing the two directly was C-03,
 * which left the transaction dialog with no income/expense categories.
 * Always go through [forTxDirection] / [DefaultCategories.categoriesForDirection].
 */
enum class CategoryKind {
    INCOME, EXPENSE, NEUTRAL;

    companion object {
        /** Maps a transaction direction to the category kind it may use. */
        fun forTxDirection(direction: String): CategoryKind? = when (direction.uppercase()) {
            "IN" -> INCOME
            "OUT" -> EXPENSE
            "NEUTRAL" -> NEUTRAL
            else -> null
        }

        fun fromStored(kind: String): CategoryKind? =
            entries.firstOrNull { it.name == kind.uppercase() }
    }
}

/** Approved default categories and seed smart-suggestion keywords. */
object DefaultCategories {

    /**
     * Visible categories assignable to a transaction with [direction]:
     * income categories for `IN`, expense categories for `OUT`, and neutral
     * categories in both cases (a neutral transaction gets neutral only).
     */
    fun categoriesForDirection(
        categories: List<CategoryEntity>,
        direction: String
    ): List<CategoryEntity> {
        val wanted = CategoryKind.forTxDirection(direction) ?: return emptyList()
        return categories.filter { cat ->
            if (cat.hidden) return@filter false
            val kind = CategoryKind.fromStored(cat.kind) ?: return@filter false
            kind == wanted || kind == CategoryKind.NEUTRAL
        }
    }

    const val CAT_INTERNAL_TRANSFER = "neutral_internal_transfer"
    const val CAT_OPENING_BALANCE = "neutral_opening_balance"

    fun createDefaults(accountId: String, now: Long): List<CategoryEntity> {
        val income = listOf(
            "inc_salary" to "حقوق",
            "inc_pension" to "بازنشستگی",
            "inc_dividend" to "سود سهام (شامل عدالت)",
            "inc_interest" to "سود بانکی",
            "inc_refund" to "بازگشت وجه",
            "inc_person" to "دریافت از شخص",
            "inc_loan" to "دریافت وام",
            "inc_other" to "سایر درآمدها"
        )
        val expense = listOf(
            "exp_groceries" to "خرید روزمره و سوپرمارکت",
            "exp_food" to "غذا و رستوران",
            "exp_transport" to "حمل‌ونقل و سوخت",
            "exp_bills" to "قبوض و خدمات",
            "exp_housing" to "مسکن و اجاره",
            "exp_health" to "درمان و دارو",
            "exp_clothing" to "پوشاک",
            "exp_education" to "آموزش",
            "exp_entertainment" to "سرگرمی و اشتراک",
            "exp_installment" to "پرداخت قسط",
            "exp_debt" to "بازپرداخت بدهی",
            "exp_check" to "پرداخت چک",
            "exp_fee" to "کارمزد بانکی",
            "exp_tax_ins" to "مالیات و بیمه",
            "exp_gift" to "هدیه و خیریه",
            "exp_person" to "انتقال به شخص",
            "exp_online" to "خرید اینترنتی",
            "exp_other" to "سایر هزینه‌ها"
        )
        val neutral = listOf(
            CAT_INTERNAL_TRANSFER to "انتقال بین حساب‌های خودم",
            CAT_OPENING_BALANCE to "مانده افتتاحیه / تعدیل تراز"
        )

        val list = mutableListOf<CategoryEntity>()
        income.forEachIndexed { i, (id, name) ->
            list.add(CategoryEntity("${accountId}_$id", accountId, name, "INCOME", true, false, i, now))
        }
        expense.forEachIndexed { i, (id, name) ->
            list.add(CategoryEntity("${accountId}_$id", accountId, name, "EXPENSE", true, false, i, now))
        }
        neutral.forEachIndexed { i, (id, name) ->
            list.add(CategoryEntity("${accountId}_$id", accountId, name, "NEUTRAL", true, false, i, now))
        }
        return list
    }

    val PREDEFINED_REASONS = listOf(
        "کارمزد بانکی", "خرید روزمره", "پرداخت قبض", "پرداخت قسط",
        "بازپرداخت بدهی", "اجاره خانه", "غذا و رستوران", "حمل‌ونقل و بنزین",
        "درمان و دارو", "خرید اینترنتی", "واریز حقوق", "انتقال به دوست یا خانواده"
    )

    /**
     * Proposes a category ID for confirmation (NEVER auto-applied).
     * Learned rules strictly override built-in seed rules.
     */
    fun suggestCategoryId(
        accountId: String,
        txType: String,
        channel: String,
        merchant: String,
        direction: String,
        learnedRules: List<SuggestionRuleEntity>
    ): String? {
        val searchBlob = PersianFormat.searchKey("$merchant $txType $channel")
        // Learned rules always override built-in seeds
        val learned = learnedRules
            .filter { searchBlob.contains(it.matchKey) }
            .maxByOrNull { it.hitCount }
        if (learned != null) return learned.categoryId

        return when {
            txType == "FEE" -> "${accountId}_exp_fee"
            txType == "SALARY" -> "${accountId}_inc_salary"
            txType == "DIVIDEND" -> "${accountId}_inc_dividend"
            txType == "PROFIT" -> "${accountId}_inc_interest"
            txType == "BILL" || searchBlob.contains("قبض") || searchBlob.contains("مخابرات") || searchBlob.contains("همراه اول") -> "${accountId}_exp_bills"
            txType == "INSTALLMENT" -> "${accountId}_exp_installment"
            txType == "INTERNET" -> "${accountId}_exp_online"
            searchBlob.contains("اسنپ") || searchBlob.contains("تپسی") || searchBlob.contains("سوخت") || searchBlob.contains("پمپ بنزین") -> "${accountId}_exp_transport"
            searchBlob.contains("داروخانه") || searchBlob.contains("بیمارستان") || searchBlob.contains("دکتر") || searchBlob.contains("کلینیک") -> "${accountId}_exp_health"
            searchBlob.contains("رستوران") || searchBlob.contains("کافه") || searchBlob.contains("فست فود") -> "${accountId}_exp_food"
            searchBlob.contains("هایپر") || searchBlob.contains("سوپر") || searchBlob.contains("افق کوروش") || searchBlob.contains("رفاه") -> "${accountId}_exp_groceries"
            searchBlob.contains("بیمه") || searchBlob.contains("مالیات") -> "${accountId}_exp_tax_ins"
            direction == "IN" -> "${accountId}_inc_person"
            else -> null
        }
    }
}
