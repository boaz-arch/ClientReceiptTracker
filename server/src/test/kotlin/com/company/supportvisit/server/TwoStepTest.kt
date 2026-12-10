package com.company.supportvisit.server

import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TwoStepTest {

    private val dataDir: File = Files.createTempDirectory("svtwostep").toFile()
    private val mailer = FakeMailer()

    // region TOTP basics

    @Test
    fun `codes match the RFC 6238 test vectors`() {
        val secret = "12345678901234567890".toByteArray()
        assertEquals("94287082", Totp.code(secret, Totp.step(59_000L), digits = 8))
        assertEquals("07081804", Totp.code(secret, Totp.step(1_111_111_109_000L), digits = 8))
        assertEquals("89005924", Totp.code(secret, Totp.step(1_234_567_890_000L), digits = 8))
        assertEquals("005924", Totp.code(secret, Totp.step(1_234_567_890_000L)))
    }

    @Test
    fun `base32 is what authenticator apps expect`() {
        val secret = "12345678901234567890".toByteArray()
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", Base32.encode(secret))
        assertTrue(Base32.decode("gezd gnbv-gy3t qojq gezdgnbvgy3tqojq").contentEquals(secret))
        val random = ByteArray(20).also(SecureRandom()::nextBytes)
        assertTrue(Base32.decode(Base32.encode(random)).contentEquals(random))
    }

    @Test
    fun `one step of clock drift is allowed, a used code is not`() {
        val secret = "12345678901234567890".toByteArray()
        val now = 1_700_000_000_000L
        val step = Totp.step(now)
        assertEquals(step, Totp.matchingStep(secret, Totp.code(secret, step), now, lastUsedStep = 0))
        assertEquals(step - 1, Totp.matchingStep(secret, Totp.code(secret, step - 1), now, lastUsedStep = 0))
        assertEquals(step + 1, Totp.matchingStep(secret, Totp.code(secret, step + 1), now, lastUsedStep = 0))
        assertNull(Totp.matchingStep(secret, Totp.code(secret, step - 2), now, lastUsedStep = 0), "too old")
        assertNull(Totp.matchingStep(secret, Totp.code(secret, step), now, lastUsedStep = step), "already used")
        assertNull(Totp.matchingStep(secret, "12a456", now, lastUsedStep = 0))
    }

    @Test
    fun `the link for the QR code names the app and the account`() {
        val uri = Totp.uri("Support Visit", "dana@a.test", "12345678901234567890".toByteArray())
        assertEquals(
            "otpauth://totp/Support%20Visit:dana%40a.test?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ" +
                "&issuer=Support%20Visit&algorithm=SHA1&digits=6&period=30",
            uri
        )
    }

    // endregion

    private fun json(r: String) = JSONObject(r)

    private suspend fun HttpClient.postJson(path: String, token: String?, body: JSONObject): HttpResponse =
        post(path) { if (token != null) bearerAuth(token); setBody(body.toString()) }

    /** Turns on 2-step verification for the holder of [token]; returns the secret and recovery codes. */
    private suspend fun HttpClient.enableTwoStep(token: String): Pair<ByteArray, List<String>> {
        val setup = postJson("/api/v1/me/two-step/setup", token, JSONObject())
        assertEquals(HttpStatusCode.OK, setup.status, setup.bodyAsText())
        val body = json(setup.bodyAsText())
        assertTrue(body.getString("uri").startsWith("otpauth://totp/"))
        val secret = Base32.decode(body.getString("secret"))

        assertEquals(HttpStatusCode.BadRequest, postJson("/api/v1/me/two-step/enable", token, JSONObject().put("code", "12345")).status,
            "a wrong code doesn't turn it on (and answers 400, not 401, so the app doesn't sign out)")

        val enable = postJson("/api/v1/me/two-step/enable", token,
            JSONObject().put("code", Totp.code(secret, Totp.step(System.currentTimeMillis()))))
        assertEquals(HttpStatusCode.OK, enable.status, enable.bodyAsText())
        val codes = json(enable.bodyAsText()).getJSONArray("recoveryCodes")
        return secret to (0 until codes.length()).map { codes.getString(it) }
    }

    @Test
    fun `with 2-step on, signing in needs the emailed code and an authenticator or recovery code`() = testApplication {
        val review = ReviewLogin("rev@a.test", "424242") // fixed emailed code, so we can sign in again at once
        application { module(testConfig(dataDir).copy(reviewLogin = review), mailer) }

        suspend fun emailStep(): JSONObject {
            val r = client.postJson("/api/v1/auth/verify", null, JSONObject().put("email", "rev@a.test").put("code", "424242"))
            assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
            return json(r.bodyAsText())
        }

        val first = emailStep().getString("token")
        val second = emailStep().getString("token")
        assertFalse(json(client.get("/api/v1/me/two-step") { bearerAuth(first) }.bodyAsText()).getBoolean("enabled"))

        val (secret, recovery) = client.enableTwoStep(first)
        assertEquals(TwoStepStore.RECOVERY_CODE_COUNT, recovery.size)
        assertTrue(recovery.all { it.matches(Regex("^[a-z2-9]{4}-[a-z2-9]{4}$")) })
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/me/two-step") { bearerAuth(second) }.status,
            "other phones signed in without the second step are signed out")
        val status = json(client.get("/api/v1/me/two-step") { bearerAuth(first) }.bodyAsText())
        assertTrue(status.getBoolean("enabled"))
        assertEquals(10, status.getInt("recoveryCodesLeft"))

        // The emailed code alone no longer gives a session.
        val pending = emailStep()
        assertTrue(pending.getBoolean("twoStepRequired"))
        assertFalse(pending.has("token"))
        val challenge = pending.getString("challenge")

        val wrong = client.postJson("/api/v1/auth/two-step", null, JSONObject().put("challenge", challenge).put("code", "abcd-efgh"))
        assertEquals(HttpStatusCode.Unauthorized, wrong.status)
        // The code for the next 30 seconds (not used yet) is accepted.
        val ok = client.postJson("/api/v1/auth/two-step", null, JSONObject().put("challenge", challenge)
            .put("code", Totp.code(secret, Totp.step(System.currentTimeMillis()) + 1)))
        assertEquals(HttpStatusCode.OK, ok.status, ok.bodyAsText())
        assertNotNull(json(ok.bodyAsText()).optString("token").takeIf { it.isNotEmpty() })
        assertEquals(HttpStatusCode.Unauthorized, client.postJson("/api/v1/auth/two-step", null,
            JSONObject().put("challenge", challenge).put("code", recovery[0])).status, "a challenge works once")

        // A recovery code works once, typed any way.
        val viaRecovery = client.postJson("/api/v1/auth/two-step", null,
            JSONObject().put("challenge", emailStep().getString("challenge")).put("code", recovery[1].uppercase().replace("-", " ")))
        assertEquals(HttpStatusCode.OK, viaRecovery.status, viaRecovery.bodyAsText())
        assertEquals(HttpStatusCode.Unauthorized, client.postJson("/api/v1/auth/two-step", null,
            JSONObject().put("challenge", emailStep().getString("challenge")).put("code", recovery[1])).status)
        assertEquals(9, json(client.get("/api/v1/me/two-step") { bearerAuth(first) }.bodyAsText()).getInt("recoveryCodesLeft"))

        // Too many wrong codes use up the challenge, even for the right code afterwards.
        val guessed = emailStep().getString("challenge")
        repeat(TwoStepStore.MAX_CHALLENGE_ATTEMPTS) {
            client.postJson("/api/v1/auth/two-step", null, JSONObject().put("challenge", guessed).put("code", "zzzz-zzzz"))
        }
        assertEquals(HttpStatusCode.Unauthorized, client.postJson("/api/v1/auth/two-step", null,
            JSONObject().put("challenge", guessed).put("code", recovery[2])).status)

        // Turning it off needs a valid code; then the emailed code is enough again.
        assertEquals(HttpStatusCode.BadRequest,
            client.postJson("/api/v1/me/two-step/disable", first, JSONObject().put("code", "zzzz-zzzz")).status)
        assertEquals(HttpStatusCode.OK,
            client.postJson("/api/v1/me/two-step/disable", first, JSONObject().put("code", recovery[3])).status)
        assertTrue(emailStep().has("token"))
    }

    @Test
    fun `a company can require 2-step verification for everyone`() = testApplication {
        application { module(testConfig(dataDir), mailer) }
        val p = People(client, mailer)
        p.company("boss@a.test")
        val techId = p.join("boss@a.test", "tech@a.test")
        val boss = p.token("boss@a.test")
        val tech = p.token("tech@a.test")

        // The admin has to turn it on for themselves first.
        assertEquals(HttpStatusCode.Conflict, client.put("/api/v1/company/two-step") { bearerAuth(boss); setBody("""{"required":true}""") }.status)
        client.enableTwoStep(boss)
        assertEquals(HttpStatusCode.Forbidden, client.put("/api/v1/company/two-step") { bearerAuth(tech); setBody("""{"required":true}""") }.status,
            "admins only")
        assertEquals(HttpStatusCode.OK, client.put("/api/v1/company/two-step") { bearerAuth(boss); setBody("""{"required":true}""") }.status)
        assertTrue(json(client.get("/api/v1/company") { bearerAuth(boss) }.bodyAsText()).getBoolean("requireTwoStep"))

        // The technician can still see where they stand and set it up, but nothing else.
        val me = json(client.get("/api/v1/me") { bearerAuth(tech) }.bodyAsText())
        assertTrue(me.getBoolean("twoStepRequired"))
        assertFalse(me.getBoolean("twoStep"))
        val blocked = client.get("/api/v1/visits?since=0") { bearerAuth(tech) }
        assertEquals(428, blocked.status.value)
        assertEquals("two_step_setup_required", json(blocked.bodyAsText()).getString("error"))
        assertEquals(HttpStatusCode.OK, client.get("/api/v1/company") { bearerAuth(tech) }.status, "branding still loads")

        client.enableTwoStep(tech)
        assertEquals(HttpStatusCode.OK, client.get("/api/v1/visits?since=0") { bearerAuth(tech) }.status)
        assertEquals(HttpStatusCode.Forbidden,
            client.postJson("/api/v1/me/two-step/disable", tech, JSONObject().put("code", "aaaa-aaaa")).status,
            "can't turn it off while the company requires it")

        // Admins see who has it on, and can reset it for someone who lost their phone.
        val members = json(client.get("/api/v1/members") { bearerAuth(boss) }.bodyAsText()).getJSONArray("items")
        assertTrue((0 until members.length()).all { members.getJSONObject(it).getBoolean("twoStep") })
        assertEquals(HttpStatusCode.Forbidden, client.delete("/api/v1/members/$techId/two-step") { bearerAuth(tech) }.status)
        assertEquals(HttpStatusCode.NotFound, client.delete("/api/v1/members/u-nobody/two-step") { bearerAuth(boss) }.status)
        assertEquals(HttpStatusCode.OK, client.delete("/api/v1/members/$techId/two-step") { bearerAuth(boss) }.status)
        assertEquals(428, client.get("/api/v1/visits?since=0") { bearerAuth(tech) }.status.value, "has to set it up again")

        // Turning the requirement off lets everyone back in as before.
        client.put("/api/v1/company/two-step") { bearerAuth(boss); setBody("""{"required":false}""") }
        assertEquals(HttpStatusCode.OK, client.get("/api/v1/visits?since=0") { bearerAuth(tech) }.status)
    }

    @Test
    fun `deleting an account removes its 2-step data`() {
        val accounts = AccountStore(File(dataDir, "accounts.db"), "x".repeat(40))
        val user = accounts.verifyLogin("gone@a.test", accounts.startLogin("gone@a.test")).second
        val secret = accounts.twoStep.startSetup(user.userId)
        accounts.twoStep.enable(user.userId, Totp.code(secret, Totp.step(System.currentTimeMillis())))
        assertTrue(accounts.twoStep.isEnabled(user.userId))
        accounts.deleteUser(user.userId)
        assertFalse(accounts.twoStep.isEnabled(user.userId))
        assertEquals(0, accounts.twoStep.recoveryCodesLeft(user.userId))
    }
}
