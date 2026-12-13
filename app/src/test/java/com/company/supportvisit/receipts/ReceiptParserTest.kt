package com.company.supportvisit.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ReceiptParserTest {

    private val today = LocalDate.of(2026, 12, 11)

    @Test
    fun `reads a typical fuel receipt`() {
        val text = """
            PAZ Yellow
            ע.מ 520031931
            Tel 03-5551234
            10/12/2026 18:42
            95 OCTANE  32.10 L
            TOTAL 230.50
            VAT 18% 35.16
            CASH 300.00
            CHANGE 69.50
        """.trimIndent()

        val g = ReceiptParser.parse(text, vatPercent = 18.0, today = today)

        assertEquals(LocalDate.of(2026, 12, 10), g.date)
        assertEquals(230.50, g.total!!, 0.001)
        assertEquals(35.16, g.vat!!, 0.001)
        assertEquals("520031931", g.vendorTaxId)
        assertEquals("PAZ Yellow", g.vendor)
    }

    @Test
    fun `without labels the largest amount is the total, and VAT is found from the amount before VAT`() {
        val text = """
            ##### ####
            1,180.00
            1,000.00
            05.11.26
        """.trimIndent()

        val g = ReceiptParser.parse(text, vatPercent = 18.0, today = today)

        assertEquals(1180.0, g.total!!, 0.001)
        assertEquals(180.0, g.vat!!, 0.001)
        assertEquals(LocalDate.of(2026, 11, 5), g.date)
        assertNull(g.vendor)
    }

    @Test
    fun `cash handed over and change are not the total`() {
        assertEquals(42.0, ReceiptParser.findTotal(listOf("COFFEE 42.00", "CASH 100.00", "CHANGE 58.00"))!!, 0.001)
    }

    @Test
    fun `future and very old dates are ignored`() {
        assertNull(ReceiptParser.findDate(listOf("valid until 31/12/2027"), today))
        assertNull(ReceiptParser.findDate(listOf("since 01/01/1998"), today))
        assertEquals(LocalDate.of(2026, 12, 1), ReceiptParser.findDate(listOf("2026-12-01"), today))
    }

    @Test
    fun `business numbers must pass the check digit, so phone numbers are skipped`() {
        assertTrue(ReceiptParser.isValidIsraeliId("520031931"))
        assertFalse(ReceiptParser.isValidIsraeliId("035551234"))
        assertFalse(ReceiptParser.isValidIsraeliId("000000000"))
        assertEquals("520031931", ReceiptParser.findTaxId(listOf("phone 035551234", "ח.פ 520031931")))
        assertNull(ReceiptParser.findTaxId(listOf("1234567890")))
    }

    @Test
    fun `amounts with thousands separators and spaces`() {
        assertEquals(listOf(1234.56, 7.0), ReceiptParser.amounts("1,234.56 x 7.00"))
        assertEquals(listOf(99.9), ReceiptParser.amounts("99 .90"))
        assertTrue(ReceiptParser.amounts("10/12/2026").isEmpty())
    }

    @Test
    fun `vat included in a gross amount`() {
        assertEquals(18.0, ReceiptParser.vatOf(118.0, 18.0), 0.001)
        assertEquals(0.0, ReceiptParser.vatOf(118.0, 0.0), 0.001)
    }

    @Test
    fun `nothing readable gives nothing`() {
        val g = ReceiptParser.parse("", 18.0, today)
        assertNull(g.date); assertNull(g.total); assertNull(g.vat); assertNull(g.vendorTaxId); assertNull(g.vendor)
    }
}

class ReceiptOcrRowsTest {

    @Test
    fun `pieces on the same printed row are joined, left to right`() {
        val text = ReceiptOcr.mergeRows(
            listOf(
                ReceiptOcr.Piece(y = 402, x = 600, height = 30, text = "230.50"),
                ReceiptOcr.Piece(y = 100, x = 50, height = 30, text = "PAZ"),
                ReceiptOcr.Piece(y = 398, x = 40, height = 30, text = "TOTAL"),
                ReceiptOcr.Piece(y = 450, x = 40, height = 30, text = "VAT 35.16")
            )
        )
        assertEquals("PAZ\nTOTAL 230.50\nVAT 35.16", text)
    }

    @Test
    fun `no text gives an empty string`() {
        assertEquals("", ReceiptOcr.mergeRows(emptyList()))
    }
}
