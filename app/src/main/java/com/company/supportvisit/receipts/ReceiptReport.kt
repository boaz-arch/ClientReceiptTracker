package com.company.supportvisit.receipts

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import com.company.supportvisit.R
import com.company.supportvisit.auth.AuthSession
import com.company.supportvisit.data.ReceiptCategory
import com.company.supportvisit.data.ReceiptEntity
import com.company.supportvisit.data.ReceiptScope
import com.company.supportvisit.team.Branding
import com.company.supportvisit.ui.labelRes
import com.company.supportvisit.utils.CsvExporter
import com.company.supportvisit.utils.DateUtils
import com.company.supportvisit.utils.Money
import com.company.supportvisit.utils.PhotoCompressor
import java.io.File
import java.time.LocalDate
import java.time.Year
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Receipts for one scope and period, ready for the accountant. */
data class ReceiptSummary(
    val scope: ReceiptScope,
    /** A month (yyyy-MM) or a whole year. */
    val month: YearMonth?,
    val year: Int,
    val receipts: List<ReceiptEntity>
) {
    val total: Double get() = receipts.sumOf { it.total }
    val vat: Double get() = receipts.sumOf { it.vat }
    val net: Double get() = total - vat

    /** Totals per category, largest first. */
    val byCategory: List<Triple<ReceiptCategory, Double, Double>>
        get() = receipts.groupBy { it.category }
            .map { (cat, list) -> Triple(cat, list.sumOf { it.total }, list.sumOf { it.vat }) }
            .sortedByDescending { it.second }

    fun periodLabel(locale: Locale = Locale.getDefault()): String =
        month?.let { it.month.getDisplayName(TextStyle.FULL_STANDALONE, locale) + " " + it.year } ?: year.toString()

    /** Receipts_Company_2026-12 or Receipts_Personal_2026. */
    fun fileBaseName(): String {
        val scopeName = if (scope == ReceiptScope.COMPANY) "Company" else "Personal"
        return "Receipts_${scopeName}_${month?.toString() ?: year.toString()}"
    }

    companion object {
        fun periodOf(month: YearMonth?, year: Int): Pair<LocalDate, LocalDate> =
            if (month != null) month.atDay(1) to month.atEndOfMonth() else Year.of(year).atDay(1) to Year.of(year).atMonth(12).atEndOfMonth()
    }
}

/** Exports receipts as CSV (opens in Excel), a PDF with every photo, or a ZIP with both and the photos. */
object ReceiptReport {

    private fun money(v: Double) = "%.2f".format(Locale.US, v)

    /** The photo's name inside the ZIP: 2026-12-10_Paz_230.50.jpg */
    fun imageName(r: ReceiptEntity, index: Int): String {
        val vendor = r.vendor.replace(Regex("[^\\p{L}\\p{N}]+"), "_").trim('_').take(30).ifEmpty { "receipt" }
        return "%03d_%s_%s_%s.jpg".format(Locale.US, index + 1, r.date, vendor, money(r.total))
    }

    /** One row per receipt, then totals. Plain numbers so Excel can sum them. Category names in English. */
    fun toCsv(s: ReceiptSummary, clientNames: Map<String, String> = emptyMap()): String = buildString {
        fun row(vararg cells: Any?) = append(cells.joinToString(",") { CsvExporter.escape(it?.toString()) }).append("\r\n")
        row("#", "Date", "Vendor", "Business number", "Category", "Description", "Client", "Total", "VAT", "Net", "Currency", "Photo")
        s.receipts.forEachIndexed { i, r ->
            row(i + 1, r.date, r.vendor, r.vendorTaxId, r.category.name.lowercase(), r.description,
                r.clientId?.let { clientNames[it] }.orEmpty(), money(r.total), money(r.vat), money(r.net), r.currency,
                if (r.imagePath != null) imageName(r, i) else "")
        }
        append("\r\n")
        row("Expenses", if (s.scope == ReceiptScope.COMPANY) "Company" else "Personal")
        row("Period", s.month?.toString() ?: s.year.toString())
        row("Receipts", s.receipts.size)
        row("Total", money(s.total))
        row("VAT", money(s.vat))
        row("Net", money(s.net))
        append("\r\n")
        row("Category", "Total", "VAT")
        s.byCategory.forEach { (cat, total, vat) -> row(cat.name.lowercase(), money(total), money(vat)) }
    }

    fun writeCsv(s: ReceiptSummary, dir: File, clientNames: Map<String, String> = emptyMap()): File {
        dir.mkdirs()
        return File(dir, s.fileBaseName() + ".csv").also { it.writeText(0xFEFF.toChar() + toCsv(s, clientNames), Charsets.UTF_8) }
    }

    /** PDF + CSV + every photo, in one file to send. */
    fun writeZip(context: Context, s: ReceiptSummary, dir: File, clientNames: Map<String, String> = emptyMap()): File {
        dir.mkdirs()
        val pdf = writePdf(context, s, dir, clientNames)
        val csv = writeCsv(s, dir, clientNames)
        val zip = File(dir, s.fileBaseName() + ".zip")
        ZipOutputStream(zip.outputStream().buffered()).use { out ->
            fun add(name: String, file: File) {
                out.putNextEntry(ZipEntry(name))
                file.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
            add(pdf.name, pdf)
            add(csv.name, csv)
            s.receipts.forEachIndexed { i, r ->
                val photo = r.imagePath?.let(::File)?.takeIf { it.exists() } ?: return@forEachIndexed
                add("receipts/" + imageName(r, i), photo)
            }
        }
        return zip
    }

    // region PDF

    private const val W = 595
    private const val H = 842
    private const val M = 40f
    private const val CONTENT = W - 2 * M

    fun writePdf(context: Context, s: ReceiptSummary, dir: File, clientNames: Map<String, String> = emptyMap()): File {
        dir.mkdirs()
        val file = File(dir, s.fileBaseName() + ".pdf")
        val doc = PdfDocument()
        val title = paint(18f, bold = true)
        val bold = paint(10.5f, bold = true)
        val body = paint(9.5f)
        val small = paint(8f).apply { color = Color.DKGRAY }
        val currency = s.receipts.firstOrNull()?.currency ?: "ILS"

        var pageNo = 0
        var page: PdfDocument.Page? = null
        var y = 0f

        fun finish() {
            page?.let { p ->
                val footer = if (s.scope == ReceiptScope.COMPANY) Branding.pageFooter(context, pageNo) else pageNo.toString()
                draw(p, footer, small, M, H - M - 12f, CONTENT, Layout.Alignment.ALIGN_CENTER)
                doc.finishPage(p)
            }
            page = null
        }

        fun newPage() {
            finish()
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, pageNo).create())
            y = M
        }

        fun ensure(height: Float) {
            if (page == null || y + height > H - M - 30f) newPage()
        }

        fun text(t: String, p: TextPaint, after: Float = 4f) {
            val h = layout(t, p, CONTENT).height.toFloat()
            ensure(h)
            draw(page!!, t, p, M, y, CONTENT)
            y += h + after
        }

        newPage()
        // Who the expenses belong to: the company (with its details), or the person.
        if (s.scope == ReceiptScope.COMPANY) {
            Branding.companyName(context).takeIf { it.isNotEmpty() }?.let { text(it, paint(13f, bold = true), 2f) }
            Branding.detailsLine(context).takeIf { it.isNotEmpty() }?.let { text(it, small, 2f) }
        } else {
            AuthSession.accountEmail.value?.let { text(it, paint(12f, bold = true), 2f) }
        }
        y += 8f
        val scopeLabel = context.getString(if (s.scope == ReceiptScope.COMPANY) R.string.receipts_company else R.string.receipts_personal)
        text(context.getString(R.string.receipts_report_title, scopeLabel, s.periodLabel()), title, 12f)

        // Table: # | date | vendor (business no.) | category | total | VAT
        val cols = floatArrayOf(24f, 62f, 189f, 95f, 75f, 70f)
        fun row(cells: List<String>, p: TextPaint) {
            val heights = cells.mapIndexed { i, c -> layout(c, p, cols[i] - 6f).height }
            val h = (heights.maxOrNull() ?: 0).toFloat() + 6f
            ensure(h)
            var x = M
            cells.forEachIndexed { i, c ->
                draw(page!!, c, p, x, y, cols[i] - 6f)
                x += cols[i]
            }
            y += h
            page!!.canvas.drawLine(M, y - 2f, M + CONTENT, y - 2f, Paint().apply { color = Color.LTGRAY; strokeWidth = 0.5f })
        }
        row(
            listOf(
                "#", context.getString(R.string.label_date), context.getString(R.string.receipt_vendor),
                context.getString(R.string.receipt_category), context.getString(R.string.receipt_total), context.getString(R.string.receipt_vat)
            ),
            bold
        )
        if (s.receipts.isEmpty()) text(context.getString(R.string.receipts_none), body, 8f)
        s.receipts.forEachIndexed { i, r ->
            val vendor = buildString {
                append(r.vendor.ifBlank { "-" })
                if (r.vendorTaxId.isNotBlank()) append("\n").append(context.getString(R.string.receipt_tax_id_short, r.vendorTaxId))
                r.clientId?.let { clientNames[it] }?.let { append("\n").append(context.getString(R.string.receipt_for_client, it)) }
                if (r.description.isNotBlank()) append("\n").append(r.description)
            }
            row(
                listOf(
                    (i + 1).toString(), DateUtils.formatForDisplay(r.date), vendor, context.getString(r.category.labelRes()),
                    Money.format(r.total, r.currency), Money.format(r.vat, r.currency)
                ),
                body
            )
        }
        y += 10f

        // Totals, then per category.
        text(context.getString(R.string.receipts_count, s.receipts.size), body, 2f)
        text(context.getString(R.string.receipts_total_line, Money.format(s.total, currency)), bold, 2f)
        text(context.getString(R.string.receipts_vat_line, Money.format(s.vat, currency)), body, 2f)
        text(context.getString(R.string.receipts_net_line, Money.format(s.net, currency)), body, 12f)
        if (s.byCategory.size > 1) {
            text(context.getString(R.string.receipts_by_category), bold, 4f)
            s.byCategory.forEach { (cat, total, vat) ->
                text(context.getString(R.string.receipts_category_line, context.getString(cat.labelRes()),
                    Money.format(total, currency), Money.format(vat, currency)), body, 2f)
            }
        }

        // Every photo on its own page, numbered like the table.
        s.receipts.forEachIndexed { i, r ->
            val path = r.imagePath?.takeIf { File(it).exists() } ?: return@forEachIndexed
            val bitmap = PhotoCompressor.loadScaled(path, 1400) ?: return@forEachIndexed
            newPage()
            text("#${i + 1}  ${DateUtils.formatForDisplay(r.date)}  ${r.vendor}  ${Money.format(r.total, r.currency)}", bold, 8f)
            val maxH = H - M - 40f - y
            val scale = minOf(CONTENT / bitmap.width, maxH / bitmap.height, 1.5f)
            val w = bitmap.width * scale
            val h = bitmap.height * scale
            val left = M + (CONTENT - w) / 2
            page!!.canvas.drawBitmap(bitmap, null, RectF(left, y, left + w, y + h), Paint(Paint.FILTER_BITMAP_FLAG))
            bitmap.recycle()
        }

        finish()
        file.outputStream().use { doc.writeTo(it) }
        doc.close()
        return file
    }

    private fun paint(size: Float, bold: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        color = Color.BLACK
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun layout(text: String, paint: TextPaint, width: Float, align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL) =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width.toInt().coerceAtLeast(1))
            .setAlignment(align)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .build()

    private fun draw(
        page: PdfDocument.Page,
        text: String,
        paint: TextPaint,
        x: Float,
        y: Float,
        width: Float,
        align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL
    ) {
        val l = layout(text, paint, width, align)
        page.canvas.save()
        page.canvas.translate(x, y)
        l.draw(page.canvas)
        page.canvas.restore()
    }

    // endregion
}
