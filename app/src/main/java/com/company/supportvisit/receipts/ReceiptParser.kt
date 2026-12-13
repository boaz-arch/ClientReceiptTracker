package com.company.supportvisit.receipts

import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.round

/** What could be read from a receipt photo. Anything missing is null; the person fills it in. */
data class ReceiptGuess(
    val date: LocalDate? = null,
    val total: Double? = null,
    val vat: Double? = null,
    val vendorTaxId: String? = null,
    val vendor: String? = null
)

/**
 * Finds the date, total, VAT and business number in the text of a receipt.
 *
 * The on-phone text recognition reads digits and Latin letters well but not Hebrew, so this
 * relies mostly on numbers: amounts with two decimals, dd/mm/yyyy dates, and the 9-digit
 * Israeli business number (validated with its check digit, which filters out phone numbers).
 */
object ReceiptParser {

    private val DATE_DMY = Regex("""(?<!\d)(\d{1,2})[./-](\d{1,2})[./-](\d{4}|\d{2})(?!\d)""")
    private val DATE_YMD = Regex("""(?<!\d)(\d{4})-(\d{1,2})-(\d{1,2})(?!\d)""")
    private val AMOUNT = Regex("""(?<![\d.,])(\d{1,3}(?:,\d{3})+|\d+)\.(\d{2})(?![\d.,]*\d)""")
    private val TAX_ID = Regex("""(?<!\d)(\d{9})(?!\d)""")
    private val TOTAL_WORDS = listOf("total", "סה\"כ", "סה''כ", "סהכ", "לתשלום", "amount", "sum", "סך")
    private val VAT_WORDS = listOf("vat", "מע\"מ", "מעמ", "מע''מ", "tax")
    private val NOT_TOTAL_WORDS = listOf("change", "עודף", "cash", "מזומן", "paid", "שולם", "tip", "טיפ", "points")

    fun parse(text: String, vatPercent: Double, today: LocalDate = LocalDate.now()): ReceiptGuess {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val date = findDate(lines, today)
        val total = findTotal(lines)
        val vat = total?.let { findVat(lines, it, vatPercent) }
        return ReceiptGuess(
            date = date,
            total = total,
            vat = vat,
            vendorTaxId = findTaxId(lines),
            vendor = findVendor(lines)
        )
    }

    // region Dates

    internal fun findDate(lines: List<String>, today: LocalDate): LocalDate? {
        val candidates = lines.flatMap { line ->
            DATE_YMD.findAll(line).mapNotNull { m ->
                date(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
            } + DATE_DMY.findAll(line).mapNotNull { m ->
                val year = m.groupValues[3].toInt().let { if (it < 100) 2000 + it else it }
                // Israel writes day/month/year.
                date(year, m.groupValues[2].toInt(), m.groupValues[1].toInt())
            }
        }
        // A receipt is from the past, and rarely older than two years.
        return candidates.firstOrNull { !it.isAfter(today.plusDays(1)) && it.isAfter(today.minusYears(2)) }
    }

    private fun date(y: Int, m: Int, d: Int): LocalDate? = runCatching { LocalDate.of(y, m, d) }.getOrNull()

    // endregion

    // region Amounts

    internal fun amounts(line: String): List<Double> =
        AMOUNT.findAll(line.replace(" ", "")).map { m ->
            (m.groupValues[1].replace(",", "") + "." + m.groupValues[2]).toDouble()
        }.toList()

    private fun String.hasAny(words: List<String>) = words.any { contains(it, ignoreCase = true) }

    internal fun findTotal(lines: List<String>): Double? {
        // An amount on a "total" line, or on the line just below it (columns are often split).
        val labelled = lines.indices.filter { lines[it].hasAny(TOTAL_WORDS) && !lines[it].hasAny(VAT_WORDS) && !lines[it].hasAny(NOT_TOTAL_WORDS) }
            .flatMap { i -> amounts(lines[i]).ifEmpty { lines.getOrNull(i + 1)?.let(::amounts).orEmpty() } }
        if (labelled.isNotEmpty()) return labelled.max()
        // Otherwise the largest amount that isn't cash handed over or change.
        return lines.filterNot { it.hasAny(NOT_TOTAL_WORDS) }.flatMap(::amounts).filter { it > 0 }.maxOrNull()
    }

    internal fun findVat(lines: List<String>, total: Double, vatPercent: Double): Double? {
        val expected = vatOf(total, vatPercent)
        val all = lines.flatMap(::amounts)
        // A VAT line, if its amount is plausible.
        val labelled = lines.indices.filter { lines[it].hasAny(VAT_WORDS) }
            .flatMap { i -> amounts(lines[i]).ifEmpty { lines.getOrNull(i + 1)?.let(::amounts).orEmpty() } }
            .filter { it < total && it > 0 }
        labelled.firstOrNull { abs(it - expected) <= 0.05 }?.let { return it }
        // Any amount that is exactly the VAT, or the amount before VAT.
        all.firstOrNull { abs(it - expected) <= 0.02 }?.let { return it }
        all.firstOrNull { it < total && abs(total - it - expected) <= 0.02 }?.let { return round2(total - it) }
        return labelled.firstOrNull()
    }

    /** VAT included in a gross amount: 118 at 18% -> 18. */
    fun vatOf(total: Double, vatPercent: Double): Double =
        if (vatPercent <= 0) 0.0 else round2(total * vatPercent / (100 + vatPercent))

    private fun round2(v: Double) = round(v * 100) / 100

    // endregion

    // region Business number and name

    internal fun findTaxId(lines: List<String>): String? =
        lines.asSequence().flatMap { TAX_ID.findAll(it.replace(" ", "")).map { m -> m.groupValues[1] } }
            .firstOrNull(::isValidIsraeliId)

    /** Israeli ID / company number check digit (alternating 1,2 weights, digit sums, mod 10). */
    fun isValidIsraeliId(id: String): Boolean {
        if (id.length != 9 || id.any { !it.isDigit() } || id.all { it == '0' }) return false
        val sum = id.mapIndexed { i, c ->
            val n = (c - '0') * (if (i % 2 == 0) 1 else 2)
            if (n > 9) n - 9 else n
        }.sum()
        return sum % 10 == 0
    }

    /** The first line near the top that reads like a name (Latin letters; Hebrew isn't recognized). */
    internal fun findVendor(lines: List<String>): String? =
        lines.take(4).firstOrNull { line ->
            val letters = line.count { it in 'a'..'z' || it in 'A'..'Z' }
            letters >= 3 && letters >= line.count { it.isDigit() } && !line.hasAny(TOTAL_WORDS + VAT_WORDS) &&
                !line.contains("receipt", ignoreCase = true) && !line.contains("invoice", ignoreCase = true)
        }?.take(60)

    // endregion
}
