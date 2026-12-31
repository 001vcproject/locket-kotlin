package com.example.modules.accounting

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import com.example.R
import com.example.core.data.BankTransactionEntity
import com.example.core.data.CategoryEntity
import com.example.core.util.JalaliCalendar
import com.example.core.util.Money
import com.example.core.util.PersianFormat
import java.io.File
import java.io.FileOutputStream

/**
 * On-demand monthly accounting report exporter (UTF-8 BOM CSV + printable Persian PDF).
 * Uses app cacheDir + FileProvider + ACTION_SEND: zero extra storage permissions required.
 */
object MonthlyReportExporter {

    private const val EXPORT_DIR = "exports"
    private const val CSV_BOM = "\uFEFF"

    /** Neutralizes spreadsheet formula injection (CWE-1236) before RFC 4180 CSV quoting. */
    fun escapeCsvCell(raw: String): String {
        val trimmedStart = raw.trimStart()
        val safe = if (trimmedStart.isNotEmpty() && trimmedStart[0] in charArrayOf('=', '+', '-', '@', '\t', '\r')) {
            "'$raw"
        } else {
            raw
        }
        val escaped = safe.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    fun buildCsvContent(
        report: MonthlyReport,
        transactions: List<BankTransactionEntity>,
        categories: List<CategoryEntity>
    ): String {
        val (mStart, mEnd) = JalaliCalendar.monthBoundsMillis(report.jalaliYear, report.jalaliMonth)
        val catMap = categories.associateBy { it.id }
        val monthTxs = transactions
            .filter { !it.deleted && !it.pendingApproval && it.occurredAt in mStart..mEnd }
            .sortedBy { it.occurredAt }

        val sb = StringBuilder()
        sb.append(CSV_BOM)
        sb.appendLine(
            listOf("تاریخ", "جهت", "مبلغ (تومان)", "مبلغ (ریال)", "بانک", "پذیرنده / شرح", "دسته‌بندی", "کارمزد (تومان)", "انتقال داخلی")
                .joinToString(",") { escapeCsvCell(it) }
        )
        for (tx in monthTxs) {
            val date = JalaliCalendar.fromEpochMillis(tx.occurredAt).formatShort()
            val dir = if (tx.direction == "IN") "واریز" else "برداشت"
            val amountToman = Money.rialToToman(tx.amountRial).toString()
            val feeToman = Money.rialToToman(tx.feeRial).toString()
            val bankName = IranianBanks.byId(tx.bankId).nameFa
            val merchant = tx.merchantOrCounterparty.ifBlank { tx.reason }
            val catName = tx.categoryId?.let { catMap[it]?.nameFa }
                ?: tx.suggestedCategoryId?.let { catMap[it]?.nameFa }
                ?: "دسته‌بندی‌نشده"
            val internal = if (tx.isInternalTransfer) "بله" else "خیر"
            sb.appendLine(
                listOf(date, dir, amountToman, tx.amountRial.toString(), bankName, merchant, catName, feeToman, internal)
                    .joinToString(",") { escapeCsvCell(it) }
            )
        }
        return sb.toString()
    }

    fun writeCsvFile(
        context: Context,
        report: MonthlyReport,
        transactions: List<BankTransactionEntity>,
        categories: List<CategoryEntity>
    ): File {
        val dir = File(context.cacheDir, EXPORT_DIR).apply { mkdirs() }
        val file = File(dir, "locket-report-${report.jalaliYear}-${report.jalaliMonth}.csv")
        file.writeText(buildCsvContent(report, transactions, categories), Charsets.UTF_8)
        return file
    }

    internal sealed interface PdfLineItem {
        data class TitleBanner(val title: String, val subtitle: String, val meta: String) : PdfLineItem
        data class SectionHeader(val title: String) : PdfLineItem
        data class KeyValue(val label: String, val value: String, val valueColor: Int = Color.parseColor("#0F172A"), val accentNote: String = "") : PdfLineItem
        data class TxTableHeader(val ignored: Boolean = false) : PdfLineItem
        data class TxRow(
            val date: String,
            val bankAndDir: String,
            val isDeposit: Boolean,
            val isInternal: Boolean,
            val merchantLines: List<String>,
            val category: String,
            val feeText: String,
            val amountText: String,
            val stripe: Boolean
        ) : PdfLineItem
        data class Divider(val gapBefore: Float = 4f, val gapAfter: Float = 10f) : PdfLineItem
        data class Spacer(val height: Float) : PdfLineItem
        data class Note(val text: String) : PdfLineItem

        fun estimatedHeight(): Float = when (this) {
            is TitleBanner -> 70f
            is SectionHeader -> 26f
            is KeyValue -> 20f
            is TxTableHeader -> 22f
            is TxRow -> 14f + (merchantLines.size.coerceAtLeast(1) * 12f)
            is Divider -> gapBefore + gapAfter + 1f
            is Spacer -> height
            is Note -> 18f
        }
    }

    internal data class PdfPagePlan(val pageNumber: Int, val items: List<PdfLineItem>)

    private const val PDF_PAGE_WIDTH = 595
    private const val PDF_PAGE_HEIGHT = 842
    private const val PDF_MARGIN_X = 32f
    private const val PDF_CONTENT_TOP = 54f
    private const val PDF_CONTENT_BOTTOM = 796f // leaves clean footer band

    /**
     * Wraps text greedily into lines that fit within [maxChars] (fallback-safe)
     * and [measure] width predicate. Ensures long Persian merchant names never
     * clip horizontally or overlap adjacent columns.
     */
    internal fun wrapTextLines(
        raw: String,
        maxWidth: Float,
        measure: (String) -> Float
    ): List<String> {
        val cleaned = raw.trim().replace(Regex("\\s+"), " ")
        if (cleaned.isEmpty()) return listOf("—")
        val words = cleaned.split(" ")
        val lines = mutableListOf<String>()
        var current = StringBuilder()
        for (word in words) {
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (current.isEmpty() || measure(candidate) <= maxWidth) {
                if (measure(word) > maxWidth && current.isEmpty()) {
                    // Break unusually long single token safely
                    var chunk = StringBuilder()
                    for (ch in word) {
                        val next = "$chunk$ch"
                        if (chunk.isNotEmpty() && measure(next) > maxWidth) {
                            lines.add(chunk.toString())
                            chunk = StringBuilder(ch.toString())
                        } else {
                            chunk.append(ch)
                        }
                    }
                    if (chunk.isNotEmpty()) current = chunk
                } else {
                    current = StringBuilder(candidate)
                }
            } else {
                lines.add(current.toString())
                current = StringBuilder(word)
            }
        }
        if (current.isNotEmpty()) lines.add(current.toString())
        return if (lines.isEmpty()) listOf("—") else lines
    }

    /**
     * Pure layout planner (two-pass): builds ALL items without truncation and
     * paginates across as many A4 pages as needed, repeating the transaction
     * table header at the top of continuation pages.
     */
    internal fun buildPdfLayout(
        report: MonthlyReport,
        forecast: CashflowForecast? = null,
        transactions: List<BankTransactionEntity> = emptyList(),
        categories: List<CategoryEntity> = emptyList(),
        measureMerchant: (String) -> Float = { it.length * 4.4f },
        generatedAtLabel: String = JalaliCalendar.today().formatLong()
    ): List<PdfPagePlan> {
        val (mStart, mEnd) = JalaliCalendar.monthBoundsMillis(report.jalaliYear, report.jalaliMonth)
        val catMap = categories.associateBy { it.id }
        val monthTxs = transactions
            .filter { !it.deleted && !it.pendingApproval && it.occurredAt in mStart..mEnd }
            .sortedBy { it.occurredAt }

        val allCategories: List<Pair<String, Long>> = if (monthTxs.isNotEmpty()) {
            monthTxs
                .filter { it.direction == "OUT" && !it.isInternalTransfer && !it.isAdjustment }
                .groupBy { tx ->
                    tx.categoryId?.let { catMap[it]?.nameFa }
                        ?: "دسته‌بندی نشده"
                }
                .mapValues { (_, list) -> list.sumOf { it.amountRial } }
                .toList()
                .sortedByDescending { it.second }
        } else {
            report.categoryBreakdown
        }

        val allMerchants: List<Pair<String, Long>> = if (monthTxs.isNotEmpty()) {
            monthTxs
                .filter { it.direction == "OUT" && it.merchantOrCounterparty.isNotBlank() && !it.isInternalTransfer }
                .groupBy { it.merchantOrCounterparty.trim() }
                .mapValues { (_, list) -> list.sumOf { it.amountRial } }
                .toList()
                .sortedByDescending { it.second }
        } else {
            report.topMerchants
        }

        val monthLabel = "${JalaliCalendar.monthName(report.jalaliMonth)} ${PersianFormat.toPersianDigits(report.jalaliYear.toString())}"
        val txCountLabel = PersianFormat.formatInt(monthTxs.size)
        val stream = mutableListOf<PdfLineItem>()

        stream.add(
            PdfLineItem.TitleBanner(
                title = "گزارش ماهانه لاکت — $monthLabel",
                subtitle = "تاریخ تولید: $generatedAtLabel",
                meta = if (monthTxs.isNotEmpty()) "تعداد تراکنش‌های تأییدشده: $txCountLabel" else "خلاصه ماهانه"
            )
        )

        // 1. Summary
        stream.add(PdfLineItem.SectionHeader("خلاصه ماه"))
        stream.add(PdfLineItem.KeyValue("درآمد ماه", Money.formatTomanFromRial(report.incomeRial, false), Color.parseColor("#047857")))
        stream.add(PdfLineItem.KeyValue("هزینه ماه", Money.formatTomanFromRial(report.expenseRial, false), Color.parseColor("#BE123C")))
        stream.add(PdfLineItem.KeyValue("مانده خالص", Money.formatTomanFromRial(report.netRial, false), Color.parseColor("#1D4ED8")))
        stream.add(PdfLineItem.KeyValue("تغییر نسبت به ماه قبل", Money.formatTomanFromRial(report.netRial - report.prevMonthNetRial, false, showSign = true)))
        stream.add(PdfLineItem.KeyValue("کارمزد بانکی", Money.formatTomanFromRial(report.feeRial, false)))
        stream.add(PdfLineItem.KeyValue("انتقال‌های داخلی", Money.formatTomanFromRial(report.internalTransferRial, false)))
        if (report.adjustmentRial != 0L) {
            stream.add(PdfLineItem.KeyValue("تعدیل‌ها", Money.formatTomanFromRial(report.adjustmentRial, false)))
        }

        // 2. Cashflow forecast
        if (forecast != null) {
            stream.add(PdfLineItem.Divider())
            stream.add(PdfLineItem.SectionHeader("پیش‌بینی پایان ماه"))
            stream.add(PdfLineItem.KeyValue("موجودی فعلی حساب‌ها", Money.formatTomanFromRial(forecast.currentBalanceRial, false)))
            stream.add(PdfLineItem.KeyValue("قبوض و تکرارشونده‌های باقیمانده", Money.formatTomanFromRial(forecast.remainingRecurringRial, false)))
            stream.add(PdfLineItem.KeyValue("بدهی‌ها و چک‌های سررسید این ماه", Money.formatTomanFromRial(forecast.dueDebtsAndChecksRial, false)))
            stream.add(PdfLineItem.KeyValue("مانده برآوردی پایان ماه", Money.formatTomanFromRial(forecast.projectedEndOfMonthRial, false), Color.parseColor("#1D4ED8")))
        }

        // 3. ALL expense categories (no truncation)
        if (allCategories.isNotEmpty()) {
            stream.add(PdfLineItem.Divider())
            stream.add(PdfLineItem.SectionHeader("تمام دسته‌بندی‌های هزینه (${PersianFormat.formatInt(allCategories.size)} مورد)"))
            val totalExp = allCategories.sumOf { it.second }.coerceAtLeast(1L)
            allCategories.forEach { (cat, rial) ->
                val pct = ((rial * 100.0) / totalExp).toInt()
                stream.add(
                    PdfLineItem.KeyValue(
                        label = "$cat (${PersianFormat.toPersianDigits(pct.toString())}٪)",
                        value = Money.formatTomanFromRial(rial, false)
                    )
                )
            }
        }

        // 4. ALL merchants (no truncation)
        if (allMerchants.isNotEmpty()) {
            stream.add(PdfLineItem.Divider())
            stream.add(PdfLineItem.SectionHeader("تمام پذیرندگان (${PersianFormat.formatInt(allMerchants.size)} مورد)"))
            allMerchants.forEach { (merchant, rial) ->
                stream.add(PdfLineItem.KeyValue(merchant, Money.formatTomanFromRial(rial, false)))
            }
        }

        // 5. FULL transaction list (no truncation)
        if (monthTxs.isNotEmpty()) {
            stream.add(PdfLineItem.Divider())
            stream.add(PdfLineItem.SectionHeader("فهرست کامل تراکنش‌های ماه ($txCountLabel تراکنش)"))
            stream.add(PdfLineItem.TxTableHeader())
            val merchantColWidth = 172f
            monthTxs.forEachIndexed { idx, tx ->
                val date = JalaliCalendar.fromEpochMillis(tx.occurredAt).formatShort()
                val bankName = IranianBanks.byId(tx.bankId).nameFa
                val dirLabel = when {
                    tx.isInternalTransfer -> "داخلی"
                    tx.direction == "IN" -> "واریز"
                    else -> "برداشت"
                }
                val merchantRaw = buildString {
                    append(tx.merchantOrCounterparty.ifBlank { tx.reason.ifBlank { tx.txType.ifBlank { "تراکنش بانکی" } } })
                    if (tx.merchantOrCounterparty.isNotBlank() && tx.reason.isNotBlank() && tx.reason != tx.merchantOrCounterparty) {
                        append(" — ")
                        append(tx.reason)
                    }
                    if (tx.isAdjustment) append(" (تعدیل)")
                }
                val lines = wrapTextLines(merchantRaw, merchantColWidth, measureMerchant)
                val catName = tx.categoryId?.let { catMap[it]?.nameFa }
                    ?: tx.suggestedCategoryId?.let { catMap[it]?.nameFa }
                    ?: "—"
                val feeText = if (tx.feeRial > 0L) PersianFormat.formatInteger(Money.rialToToman(tx.feeRial)) else "—"
                val amountPrefix = if (tx.direction == "IN") "+" else "−"
                val amountText = if (tx.isInternalTransfer) {
                    PersianFormat.formatInteger(Money.rialToToman(tx.amountRial))
                } else {
                    "$amountPrefix${PersianFormat.formatInteger(Money.rialToToman(tx.amountRial))}"
                }
                stream.add(
                    PdfLineItem.TxRow(
                        date = date,
                        bankAndDir = "$bankName • $dirLabel",
                        isDeposit = tx.direction == "IN",
                        isInternal = tx.isInternalTransfer,
                        merchantLines = lines,
                        category = catName,
                        feeText = feeText,
                        amountText = amountText,
                        stripe = idx % 2 == 1
                    )
                )
            }
        } else if (transactions.isNotEmpty()) {
            stream.add(PdfLineItem.Divider())
            stream.add(PdfLineItem.Note("هیچ تراکنش تأییدشده‌ای برای این ماه ثبت نشده است."))
        }

        // Paginate cleanly across A4 pages.
        val pages = mutableListOf<PdfPagePlan>()
        var currentItems = mutableListOf<PdfLineItem>()
        var y = PDF_CONTENT_TOP
        var inTxSection = false

        fun flushPage() {
            if (currentItems.isNotEmpty()) {
                pages.add(PdfPagePlan(pages.size + 1, currentItems))
                currentItems = mutableListOf()
                y = PDF_CONTENT_TOP
            }
        }

        var i = 0
        while (i < stream.size) {
            val item = stream[i]
            val h = item.estimatedHeight()
            // Avoid orphaned section headers or orphaned table header at bottom of page
            val minNeeded = when (item) {
                is PdfLineItem.SectionHeader -> {
                    val nextH = stream.getOrNull(i + 1)?.estimatedHeight() ?: 0f
                    h + nextH.coerceAtMost(48f)
                }
                is PdfLineItem.TxTableHeader -> {
                    val nextH = stream.getOrNull(i + 1)?.estimatedHeight() ?: 0f
                    h + nextH
                }
                else -> h
            }
            if (currentItems.isNotEmpty() && y + minNeeded > PDF_CONTENT_BOTTOM) {
                flushPage()
                if (inTxSection && item is PdfLineItem.TxRow) {
                    val hdr = PdfLineItem.TxTableHeader()
                    currentItems.add(hdr)
                    y += hdr.estimatedHeight()
                }
            }
            if (item is PdfLineItem.TxTableHeader) inTxSection = true
            if (item is PdfLineItem.Divider && currentItems.isEmpty()) {
                // Skip leading divider at very top of a continuation page
                i++
                continue
            }
            currentItems.add(item)
            y += h
            i++
        }
        flushPage()
        if (pages.isEmpty()) {
            pages.add(PdfPagePlan(1, listOf(PdfLineItem.Note("گزارشی برای نمایش وجود ندارد."))))
        }
        return pages
    }

    fun writePdfFile(
        context: Context,
        report: MonthlyReport,
        forecast: CashflowForecast? = null,
        transactions: List<BankTransactionEntity> = emptyList(),
        categories: List<CategoryEntity> = emptyList()
    ): File {
        val dir = File(context.cacheDir, EXPORT_DIR).apply { mkdirs() }
        val file = File(dir, "locket-report-${report.jalaliYear}-${report.jalaliMonth}.pdf")
        val doc = PdfDocument()

        val typeface = runCatching {
            ResourcesCompat.getFont(context, R.font.vazirmatn)
        }.getOrNull() ?: Typeface.DEFAULT
        val boldTypeface = Typeface.create(typeface, Typeface.BOLD)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 18f
            textAlign = Paint.Align.RIGHT
            this.typeface = boldTypeface
        }
        val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#475569")
            textSize = 10f
            textAlign = Paint.Align.RIGHT
            this.typeface = typeface
        }
        val headerBandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            textSize = 8.5f
            textAlign = Paint.Align.RIGHT
            this.typeface = typeface
        }
        val footerPaintLeft = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            textSize = 8.5f
            textAlign = Paint.Align.LEFT
            this.typeface = typeface
        }
        val sectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1D4ED8")
            textSize = 12f
            textAlign = Paint.Align.RIGHT
            this.typeface = boldTypeface
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1E293B")
            textSize = 10f
            textAlign = Paint.Align.RIGHT
            this.typeface = typeface
        }
        val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 10f
            textAlign = Paint.Align.LEFT
            this.typeface = boldTypeface
        }
        val tableHeaderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 8.5f
            textAlign = Paint.Align.RIGHT
            this.typeface = boldTypeface
        }
        val cellRightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1E293B")
            textSize = 8.2f
            textAlign = Paint.Align.RIGHT
            this.typeface = typeface
        }
        val cellLeftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 8.2f
            textAlign = Paint.Align.LEFT
            this.typeface = boldTypeface
        }
        val stripePaint = Paint().apply {
            color = Color.parseColor("#F8FAFC")
            style = Paint.Style.FILL
        }
        val headerBgPaint = Paint().apply {
            color = Color.parseColor("#EFF6FF")
            style = Paint.Style.FILL
        }
        val dividerPaint = Paint().apply {
            color = Color.parseColor("#CBD5E1")
            strokeWidth = 0.8f
        }
        val lightDividerPaint = Paint().apply {
            color = Color.parseColor("#E2E8F0")
            strokeWidth = 0.5f
        }

        val pages = buildPdfLayout(
            report = report,
            forecast = forecast,
            transactions = transactions,
            categories = categories,
            measureMerchant = { text -> cellRightPaint.measureText(text) }
        )
        val totalPages = pages.size
        val monthLabel = "${JalaliCalendar.monthName(report.jalaliMonth)} ${PersianFormat.toPersianDigits(report.jalaliYear.toString())}"
        val leftX = PDF_MARGIN_X
        val rightX = PDF_PAGE_WIDTH - PDF_MARGIN_X

        // RTL column anchors (right edges for right-aligned text, left edge for amount)
        val colDateRight = rightX - 4f
        val colBankRight = rightX - 62f
        val colMerchantRight = rightX - 152f
        val colCatRight = rightX - 332f
        val colFeeRight = rightX - 406f
        val colAmountLeft = leftX + 4f

        for (pagePlan in pages) {
            val pageInfo = PdfDocument.PageInfo.Builder(PDF_PAGE_WIDTH, PDF_PAGE_HEIGHT, pagePlan.pageNumber).create()
            val page = doc.startPage(pageInfo)
            val canvas = page.canvas

            // Running header on continuation pages
            if (pagePlan.pageNumber > 1) {
                canvas.drawText("گزارش ماهانه لاکت — $monthLabel", rightX, 28f, headerBandPaint)
                canvas.drawLine(leftX, 34f, rightX, 34f, lightDividerPaint)
            }

            var y = PDF_CONTENT_TOP
            for (item in pagePlan.items) {
                when (item) {
                    is PdfLineItem.TitleBanner -> {
                        canvas.drawText(item.title, rightX, y + 8f, titlePaint)
                        canvas.drawText(item.subtitle, rightX, y + 28f, subtitlePaint)
                        canvas.drawText(item.meta, leftX, y + 28f, Paint(subtitlePaint).apply { textAlign = Paint.Align.LEFT })
                        canvas.drawLine(leftX, y + 40f, rightX, y + 40f, dividerPaint)
                        y += item.estimatedHeight()
                    }
                    is PdfLineItem.SectionHeader -> {
                        canvas.drawText(item.title, rightX, y + 12f, sectionPaint)
                        y += item.estimatedHeight()
                    }
                    is PdfLineItem.KeyValue -> {
                        canvas.drawText(item.label, rightX, y + 11f, labelPaint)
                        valuePaint.color = item.valueColor
                        canvas.drawText(item.value, leftX, y + 11f, valuePaint)
                        y += item.estimatedHeight()
                    }
                    is PdfLineItem.Divider -> {
                        y += item.gapBefore
                        canvas.drawLine(leftX, y, rightX, y, dividerPaint)
                        y += item.gapAfter + 1f
                    }
                    is PdfLineItem.Spacer -> y += item.height
                    is PdfLineItem.Note -> {
                        canvas.drawText(item.text, rightX, y + 12f, subtitlePaint)
                        y += item.estimatedHeight()
                    }
                    is PdfLineItem.TxTableHeader -> {
                        canvas.drawRect(leftX, y - 2f, rightX, y + 18f, headerBgPaint)
                        canvas.drawText("تاریخ", colDateRight, y + 11f, tableHeaderPaint)
                        canvas.drawText("بانک / نوع", colBankRight, y + 11f, tableHeaderPaint)
                        canvas.drawText("پذیرنده / شرح", colMerchantRight, y + 11f, tableHeaderPaint)
                        canvas.drawText("دسته‌بندی", colCatRight, y + 11f, tableHeaderPaint)
                        canvas.drawText("کارمزد", colFeeRight, y + 11f, tableHeaderPaint)
                        canvas.drawText("مبلغ (تومان)", colAmountLeft, y + 11f, Paint(tableHeaderPaint).apply { textAlign = Paint.Align.LEFT })
                        y += item.estimatedHeight()
                    }
                    is PdfLineItem.TxRow -> {
                        val rowH = item.estimatedHeight()
                        if (item.stripe) {
                            canvas.drawRect(leftX, y - 2f, rightX, y + rowH - 2f, stripePaint)
                        }
                        val baseTextY = y + 10f
                        cellRightPaint.color = Color.parseColor("#475569")
                        canvas.drawText(item.date, colDateRight, baseTextY, cellRightPaint)
                        cellRightPaint.color = when {
                            item.isInternal -> Color.parseColor("#64748B")
                            item.isDeposit -> Color.parseColor("#047857")
                            else -> Color.parseColor("#BE123C")
                        }
                        canvas.drawText(item.bankAndDir, colBankRight, baseTextY, cellRightPaint)
                        cellRightPaint.color = Color.parseColor("#0F172A")
                        item.merchantLines.forEachIndexed { lineIdx, line ->
                            canvas.drawText(line, colMerchantRight, baseTextY + (lineIdx * 12f), cellRightPaint)
                        }
                        cellRightPaint.color = Color.parseColor("#475569")
                        canvas.drawText(item.category.take(18), colCatRight, baseTextY, cellRightPaint)
                        canvas.drawText(item.feeText, colFeeRight, baseTextY, cellRightPaint)
                        cellLeftPaint.color = when {
                            item.isInternal -> Color.parseColor("#475569")
                            item.isDeposit -> Color.parseColor("#047857")
                            else -> Color.parseColor("#BE123C")
                        }
                        canvas.drawText(item.amountText, colAmountLeft, baseTextY, cellLeftPaint)
                        canvas.drawLine(leftX, y + rowH - 2f, rightX, y + rowH - 2f, lightDividerPaint)
                        y += rowH
                    }
                }
            }

            // Footer with page number X of Y (Persian digits)
            val footerY = 820f
            canvas.drawLine(leftX, 806f, rightX, 806f, lightDividerPaint)
            canvas.drawText("لاکت • گزارش مالی ماهانه (همه ارقام به تومان)", rightX, footerY, headerBandPaint)
            val pageText = "صفحه ${PersianFormat.toPersianDigits(pagePlan.pageNumber.toString())} از ${PersianFormat.toPersianDigits(totalPages.toString())}"
            canvas.drawText(pageText, leftX, footerY, footerPaintLeft)

            doc.finishPage(page)
        }
        FileOutputStream(file).use { out -> doc.writeTo(out) }
        doc.close()
        return file
    }

    fun buildShareIntent(context: Context, file: File, mimeType: String, titleFa: String): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, titleFa)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
