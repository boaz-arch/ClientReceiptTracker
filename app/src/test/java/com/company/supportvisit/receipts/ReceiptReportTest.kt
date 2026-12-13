package com.company.supportvisit.receipts

import com.company.supportvisit.data.ReceiptCategory
import com.company.supportvisit.data.ReceiptEntity
import com.company.supportvisit.data.ReceiptScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class ReceiptReportTest {

    private fun r(id: String, date: String, vendor: String, total: Double, vat: Double, cat: ReceiptCategory, image: String? = null) =
        ReceiptEntity(id = id, date = date, vendor = vendor, total = total, vat = vat, category = cat, imagePath = image,
            scope = ReceiptScope.COMPANY, clientId = if (id == "a") "c1" else null)

    private val summary = ReceiptSummary(
        ReceiptScope.COMPANY, YearMonth.of(2026, 12), 2026,
        listOf(
            r("a", "2026-12-01", "Paz \"Yellow\"", 230.50, 35.16, ReceiptCategory.FUEL, image = "/x/a.jpg"),
            r("b", "2026-12-03", "Office Depot", 118.0, 18.0, ReceiptCategory.OFFICE),
            r("c", "2026-12-09", "Sonol", 100.0, 15.25, ReceiptCategory.FUEL)
        )
    )

    @Test
    fun `totals and categories`() {
        assertEquals(448.50, summary.total, 0.001)
        assertEquals(68.41, summary.vat, 0.001)
        assertEquals(380.09, summary.net, 0.001)
        val fuel = summary.byCategory.first()
        assertEquals(ReceiptCategory.FUEL, fuel.first)
        assertEquals(330.50, fuel.second, 0.001)
    }

    @Test
    fun `csv has a row per receipt, escaped, with totals`() {
        val csv = ReceiptReport.toCsv(summary, mapOf("c1" to "Acme"))
        val lines = csv.split("\r\n")
        assertEquals("\"#\",\"Date\",\"Vendor\",\"Business number\",\"Category\",\"Description\",\"Client\",\"Total\",\"VAT\",\"Net\",\"Currency\",\"Photo\"", lines[0])
        assertEquals("\"1\",\"2026-12-01\",\"Paz \"\"Yellow\"\"\",\"\",\"fuel\",\"\",\"Acme\",\"230.50\",\"35.16\",\"195.34\",\"ILS\",\"001_2026-12-01_Paz_Yellow_230.50.jpg\"", lines[1])
        assertTrue(lines[2].endsWith("\"ILS\",\"\""))
        assertTrue(csv.contains("\"Total\",\"448.50\""))
        assertTrue(csv.contains("\"fuel\",\"330.50\",\"50.41\""))
    }

    @Test
    fun `periods and file names`() {
        assertEquals(LocalDate.of(2026, 2, 1) to LocalDate.of(2026, 2, 28), ReceiptSummary.periodOf(YearMonth.of(2026, 2), 2026))
        assertEquals(LocalDate.of(2026, 1, 1) to LocalDate.of(2026, 12, 31), ReceiptSummary.periodOf(null, 2026))
        assertEquals("Receipts_Company_2026-12", summary.fileBaseName())
        assertEquals("Receipts_Personal_2026", ReceiptSummary(ReceiptScope.PERSONAL, null, 2026, emptyList()).fileBaseName())
    }
}
