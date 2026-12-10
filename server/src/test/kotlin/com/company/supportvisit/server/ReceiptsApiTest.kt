package com.company.supportvisit.server

import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReceiptsApiTest {

    private val dataDir: File = Files.createTempDirectory("svreceipts").toFile()
    private val mailer = FakeMailer()

    private fun receipt(id: String, scope: String = "COMPANY") = JSONObject()
        .put("id", id).put("scope", scope).put("date", "2026-12-01").put("vendor", "Paz")
        .put("total", 230.5).put("vat", 35.16).put("category", "FUEL")

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)

    @Test
    fun `receipts are private to the person who added them, managers included`() = testApplication {
        application { module(testConfig(dataDir), mailer) }
        val p = People(client, mailer)
        p.company("boss@a.test")
        p.join("boss@a.test", "tech@a.test")
        val boss = p.token("boss@a.test")
        val tech = p.token("tech@a.test")

        val r1 = receipt("rcpt-1")
        assertEquals(HttpStatusCode.OK, client.put("/api/v1/receipts/rcpt-1") { bearerAuth(tech); setBody(r1.toString()) }.status)
        client.put("/api/v1/receipts/rcpt-2") { bearerAuth(tech); setBody(receipt("rcpt-2", "PERSONAL").toString()) }

        val mine = JSONObject(client.get("/api/v1/receipts?since=0") { bearerAuth(tech) }.bodyAsText()).getJSONArray("items")
        assertEquals(2, mine.length())
        val bosses = JSONObject(client.get("/api/v1/receipts?since=0") { bearerAuth(boss) }.bodyAsText()).getJSONArray("items")
        assertEquals(0, bosses.length(), "the admin doesn't receive a technician's receipts")

        // Nobody else can overwrite, read the photo of, or delete someone's receipt.
        assertEquals(HttpStatusCode.Forbidden, client.put("/api/v1/receipts/rcpt-1") { bearerAuth(boss); setBody(r1.toString()) }.status)
        assertEquals(HttpStatusCode.OK, client.put("/api/v1/receipts/rcpt-1/image") { bearerAuth(tech); setBody(jpeg) }.status)
        assertEquals(HttpStatusCode.Forbidden, client.put("/api/v1/receipts/rcpt-1/image") { bearerAuth(boss); setBody(jpeg) }.status)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/receipts/rcpt-1/image") { bearerAuth(boss) }.status)
        assertEquals(HttpStatusCode.NotFound, client.delete("/api/v1/receipts/rcpt-1") { bearerAuth(boss) }.status)

        val image = client.get("/api/v1/receipts/rcpt-1/image") { bearerAuth(tech) }
        assertEquals(HttpStatusCode.OK, image.status)
        assertTrue(image.bodyAsBytes().contentEquals(jpeg))

        // Only JPEG photos are stored.
        assertEquals(HttpStatusCode.BadRequest,
            client.put("/api/v1/receipts/rcpt-2/image") { bearerAuth(tech); setBody("<html>".toByteArray()) }.status)

        // Deleting leaves a tombstone for the owner's other phones, and the photo is gone.
        assertEquals(HttpStatusCode.OK, client.delete("/api/v1/receipts/rcpt-1") { bearerAuth(tech) }.status)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/receipts/rcpt-1/image") { bearerAuth(tech) }.status)
        val after = JSONObject(client.get("/api/v1/receipts?since=0") { bearerAuth(tech) }.bodyAsText()).getJSONArray("items")
        val tomb = (0 until after.length()).map { after.getJSONObject(it) }.single { it.getString("id") == "rcpt-1" }
        assertTrue(tomb.getBoolean("deleted"))
        assertFalse(tomb.has("vendor"))
        assertEquals(HttpStatusCode.Gone, client.put("/api/v1/receipts/rcpt-1") { bearerAuth(tech); setBody(r1.toString()) }.status,
            "an old edit from another phone doesn't bring it back")
        assertEquals(HttpStatusCode.OK, client.delete("/api/v1/receipts/rcpt-1") { bearerAuth(tech) }.status, "deleting twice is fine")
        assertEquals(HttpStatusCode.NotFound, client.delete("/api/v1/receipts/never-existed") { bearerAuth(tech) }.status)
    }

    @Test
    fun `deleting an account removes its receipts and photos, even when visits are kept`() {
        val store = Store(File(dataDir, "r.db"))
        val files = FileStore(dataDir, 1_000_000)
        store.upsert(Store.Kind.RECEIPTS, "t1", "r1", receipt("r1"), "tech@a.test", createdBy = "oid")
        store.upsert(Store.Kind.RECEIPTS, "t1", "r2", receipt("r2"), "other@a.test", createdBy = "oid-other")
        files.saveReceiptImage("t1", "r1", jpeg.inputStream())

        store.requestDeletion(Store.DeletionRequest("t1", "oid", "tech@a.test", true, 0, purgeAt = 1000))
        AccountPurge.run(store, files, now = 1000)

        val changes = store.changesSince(Store.Kind.RECEIPTS, "t1", 0).associateBy { it.id }
        assertTrue(changes.getValue("r1").data.getBoolean("deleted"))
        assertFalse(changes.getValue("r2").data.optBoolean("deleted"), "a coworker's receipt stays")
        assertFalse(files.receiptImage("t1", "r1").exists())
    }
}
