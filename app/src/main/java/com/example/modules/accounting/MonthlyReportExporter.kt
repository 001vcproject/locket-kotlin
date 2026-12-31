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

    fun writePdfFile(
        context: Context,
        report: MonthlyReport,
        forecast: CashflowForecast? = null
    ): File {
        val dir = File(context.cacheDir, EXPORT_DIR).apply { mkdirs() }
        val file = File(dir, "locket-report-${report.jalaliYear}-${report.jalaliMonth}.pdf")
        val doc = PdfDocument()
        val pageWidth = 595 // A4 points
        val pageHeight = 842
        val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, 1).create()
        val page = doc.startPage(pageInfo)
        val canvas = page.canvas
        val rightX = pageWidth - 40f
        val leftX = 40f
        var y = 52f

        val typeface = runCatching {
            ResourcesCompat.getFont(context, R.font.vazirmatn)
        }.getOrNull() ?: Typeface.DEFAULT

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 20f
            textAlign = Paint.Align.RIGHT
            this.typeface = Typeface.create(typeface, Typeface.BOLD)
        }
        val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#475569")
            textSize = 11f
            textAlign = Paint.Align.RIGHT
            this.typeface = typeface
        }
        val sectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1D4ED8")
            textSize = 13f
            textAlign = Paint.Align.RIGHT
            this.typeface = Typeface.create(typeface, Typeface.BOLD)
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1E293B")
            textSize = 11f
            textAlign = Paint.Align.RIGHT
            this.typeface = typeface
        }
        val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 11f
            textAlign = Paint.Align.LEFT
            this.typeface = Typeface.create(typeface, Typeface.BOLD)
        }
        val dividerPaint = Paint().apply {
            color = Color.parseColor("#CBD5E1")
            strokeWidth = 1f
        }

        val monthLabel = "${JalaliCalendar.monthName(report.jalaliMonth)} ${PersianFormat.toPersianDigits(report.jalaliYear.toString())}"
        canvas.drawText("گزارش ماهانه لاکت — $monthLabel", rightX, y, titlePaint)
        y += 22f
        canvas.drawText("تاریخ تولید: ${JalaliCalendar.today().formatLong()}", rightX, y, subtitlePaint)
        y += 18f
        canvas.drawLine(leftX, y, rightX, y, dividerPaint)
        y += 24f

        fun drawRow(label: String, value: String) {
            if (y > pageHeight - 48f) return
            canvas.drawText(label, rightX, y, labelPaint)
            canvas.drawText(value, leftX, y, valuePaint)
            y += 20f
        }

        canvas.drawText("خلاصه ماه", rightX, y, sectionPaint)
        y += 20f
        drawRow("درآمد ماه", Money.formatTomanFromRial(report.incomeRial, false))
        drawRow("هزینه ماه", Money.formatTomanFromRial(report.expenseRial, false))
        drawRow("مانده خالص", Money.formatTomanFromRial(report.netRial, false))
        drawRow("کارمزد بانکی", Money.formatTomanFromRial(report.feeRial, false))
        drawRow("انتقال‌های داخلی", Money.formatTomanFromRial(report.internalTransferRial, false))
        y += 10f

        if (forecast != null) {
            canvas.drawLine(leftX, y, rightX, y, dividerPaint)
            y += 20f
            canvas.drawText("پیش‌بینی پایان ماه", rightX, y, sectionPaint)
            y += 20f
            drawRow("موجودی فعلی حساب‌ها", Money.formatTomanFromRial(forecast.currentBalanceRial, false))
            drawRow("قبوض/تکرارشونده‌های باقیمانده", Money.formatTomanFromRial(forecast.remainingRecurringRial, false))
            drawRow("بدهی‌ها و چک‌های سررسید این ماه", Money.formatTomanFromRial(forecast.dueDebtsAndChecksRial, false))
            drawRow("مانده برآوردی پایان ماه", Money.formatTomanFromRial(forecast.projectedEndOfMonthRial, false))
            y += 10f
        }

        if (report.categoryBreakdown.isNotEmpty()) {
            canvas.drawLine(leftX, y, rightX, y, dividerPaint)
            y += 20f
            canvas.drawText("تفکیک هزینه بر اساس دسته‌بندی", rightX, y, sectionPaint)
            y += 20f
            report.categoryBreakdown.take(12).forEach { (cat, rial) ->
                drawRow(cat, Money.formatTomanFromRial(rial, false))
            }
            y += 10f
        }

        if (report.topMerchants.isNotEmpty()) {
            canvas.drawLine(leftX, y, rightX, y, dividerPaint)
            y += 20f
            canvas.drawText("پذیرندگان برتر", rightX, y, sectionPaint)
            y += 20f
            report.topMerchants.take(10).forEach { (merchant, rial) ->
                drawRow(merchant, Money.formatTomanFromRial(rial, false))
            }
        }

        doc.finishPage(page)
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
