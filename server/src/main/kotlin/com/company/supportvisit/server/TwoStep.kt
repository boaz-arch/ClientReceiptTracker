package com.company.supportvisit.server

import java.net.URLEncoder
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.Connection
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The company requires 2-step verification and this person hasn't set it up yet (HTTP 428). */
class TwoStepSetupRequiredException : Exception("two_step_setup_required")

/** A code entered in a signed-in screen was wrong (HTTP 400, so the app doesn't sign out). */
class InvalidTwoStepCodeException : Exception("invalid_code")

/**
 * Time-based one-time passwords (RFC 6238): 6 digits, 30 seconds, HMAC-SHA1. This is the
 * standard that Microsoft Authenticator, Google Authenticator, 1Password and others use.
 */
object Totp {
    const val PERIOD_SECONDS = 30L
    const val DIGITS = 6
    private const val SECRET_BYTES = 20

    fun newSecret(random: SecureRandom): ByteArray = ByteArray(SECRET_BYTES).also(random::nextBytes)

    fun step(nowMs: Long): Long = Math.floorDiv(nowMs / 1000, PERIOD_SECONDS)

    fun code(secret: ByteArray, step: Long, digits: Int = DIGITS): String {
        val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(secret, "HmacSHA1")) }
        val hash = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array())
        val offset = hash.last().toInt() and 0x0f
        val binary = ((hash[offset].toInt() and 0x7f) shl 24) or
            ((hash[offset + 1].toInt() and 0xff) shl 16) or
            ((hash[offset + 2].toInt() and 0xff) shl 8) or
            (hash[offset + 3].toInt() and 0xff)
        var mod = 1
        repeat(digits) { mod *= 10 }
        return (binary % mod).toString().padStart(digits, '0')
    }

    /**
     * The time step [code] belongs to, allowing one step of clock drift either way, or null.
     * Steps up to [lastUsedStep] are refused so a code can't be used twice.
     */
    fun matchingStep(secret: ByteArray, code: String, nowMs: Long, lastUsedStep: Long): Long? {
        if (code.length != DIGITS || code.any { !it.isDigit() }) return null
        val current = step(nowMs)
        var match: Long? = null
        // Check every candidate (no early exit) so timing doesn't reveal which one matched.
        for (s in current - 1..current + 1) {
            val ok = MessageDigest.isEqual(code(secret, s).toByteArray(), code.toByteArray())
            if (ok && s > lastUsedStep && match == null) match = s
        }
        return match
    }

    /** The link authenticator apps read from the QR code. */
    fun uri(issuer: String, account: String, secret: ByteArray): String {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        return "otpauth://totp/${enc(issuer)}:${enc(account)}?secret=${Base32.encode(secret)}" +
            "&issuer=${enc(issuer)}&algorithm=SHA1&digits=$DIGITS&period=$PERIOD_SECONDS"
    }
}

/** RFC 4648 base32 without padding (the format authenticator apps expect). */
object Base32 {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun encode(data: ByteArray): String {
        val out = StringBuilder()
        var buffer = 0
        var bits = 0
        for (b in data) {
            buffer = (buffer shl 8) or (b.toInt() and 0xff)
            bits += 8
            while (bits >= 5) {
                out.append(ALPHABET[(buffer shr (bits - 5)) and 31])
                bits -= 5
            }
        }
        if (bits > 0) out.append(ALPHABET[(buffer shl (5 - bits)) and 31])
        return out.toString()
    }

    fun decode(text: String): ByteArray {
        val clean = text.uppercase().filter { it != '=' && !it.isWhitespace() && it != '-' }
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (c in clean) {
            val v = ALPHABET.indexOf(c)
            require(v >= 0) { "Not base32" }
            buffer = (buffer shl 5) or v
            bits += 5
            if (bits >= 8) {
                out.write((buffer shr (bits - 8)) and 0xff)
                bits -= 8
            }
        }
        return out.toByteArray()
    }
}

/**
 * 2-step verification for sign-in: after the emailed code, a code from an authenticator app
 * (or a one-time recovery code). Authenticator secrets are stored encrypted (AES-GCM, key
 * derived from LINK_SECRET); recovery codes and sign-in challenges only as HMACs.
 *
 * Shares the accounts database connection and lock with [AccountStore].
 */
class TwoStepStore internal constructor(
    private val connection: Connection,
    private val lock: Any,
    secret: String,
    private val random: SecureRandom
) {
    companion object {
        const val RECOVERY_CODE_COUNT = 10
        const val CHALLENGE_TTL_MS = 5L * 60 * 1000
        const val MAX_CHALLENGE_ATTEMPTS = 5
        private const val RECOVERY_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"

        /** Recovery codes are typed as xxxx-xxxx; case, spaces and dashes don't matter. */
        fun normalizeRecoveryCode(code: String) = code.lowercase().filter { it.isLetterOrDigit() }
    }

    private val macKey = SecretKeySpec(derive(secret, "two-step-mac"), "HmacSHA256")
    private val aesKey = SecretKeySpec(derive(secret, "two-step-aes"), "AES")

    init {
        connection.createStatement().use { st ->
            st.execute(
                "CREATE TABLE IF NOT EXISTS two_step (user_id TEXT PRIMARY KEY, secret_enc TEXT NOT NULL, " +
                    "enabled INTEGER NOT NULL, last_step INTEGER NOT NULL, created_at INTEGER NOT NULL, enabled_at INTEGER)"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS two_step_recovery (user_id TEXT NOT NULL, code_hash TEXT NOT NULL, " +
                    "used_at INTEGER, PRIMARY KEY (user_id, code_hash))"
            )
            st.execute(
                "CREATE TABLE IF NOT EXISTS two_step_challenges (challenge_hash TEXT PRIMARY KEY, user_id TEXT NOT NULL, " +
                    "expires_at INTEGER NOT NULL, attempts INTEGER NOT NULL)"
            )
        }
    }

    fun isEnabled(userId: String): Boolean = synchronized(lock) {
        connection.prepareStatement("SELECT enabled FROM two_step WHERE user_id = ?").use { ps ->
            ps.setString(1, userId)
            ps.executeQuery().use { rs -> rs.next() && rs.getInt(1) == 1 }
        }
    }

    fun recoveryCodesLeft(userId: String): Int = synchronized(lock) {
        connection.prepareStatement("SELECT COUNT(*) FROM two_step_recovery WHERE user_id = ? AND used_at IS NULL").use { ps ->
            ps.setString(1, userId)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
        }
    }

    /**
     * Starts setting up (or starts over, if not finished): a new secret, not active until
     * [enable] confirms a code from the app. Returns the secret for the QR code.
     */
    fun startSetup(userId: String, now: Long = System.currentTimeMillis()): ByteArray = synchronized(lock) {
        require(!isEnabled(userId)) { "2-step verification is already on" }
        val secret = Totp.newSecret(random)
        connection.prepareStatement(
            "INSERT OR REPLACE INTO two_step (user_id, secret_enc, enabled, last_step, created_at, enabled_at) VALUES (?, ?, 0, 0, ?, NULL)"
        ).use { ps ->
            ps.setString(1, userId); ps.setString(2, encrypt(secret)); ps.setLong(3, now); ps.executeUpdate()
        }
        secret
    }

    /** Turns it on once the person proves the app works. Returns fresh recovery codes. */
    fun enable(userId: String, code: String, now: Long = System.currentTimeMillis()): List<String> = synchronized(lock) {
        val (secret, enabled, lastStep) = row(userId) ?: throw IllegalArgumentException("Start the setup first")
        require(!enabled) { "2-step verification is already on" }
        val step = Totp.matchingStep(secret, code.trim(), now, lastStep) ?: throw InvalidTwoStepCodeException()
        connection.prepareStatement("UPDATE two_step SET enabled = 1, last_step = ?, enabled_at = ? WHERE user_id = ?").use { ps ->
            ps.setLong(1, step); ps.setLong(2, now); ps.setString(3, userId); ps.executeUpdate()
        }
        newRecoveryCodes(userId)
    }

    /**
     * Checks a code from the authenticator app (6 digits) or a recovery code (used up). Each
     * authenticator code works only once.
     */
    fun verify(userId: String, code: String, now: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        val (secret, enabled, lastStep) = row(userId) ?: return@synchronized false
        if (!enabled) return@synchronized false
        val trimmed = code.trim()
        if (trimmed.length == Totp.DIGITS && trimmed.all { it.isDigit() }) {
            val step = Totp.matchingStep(secret, trimmed, now, lastStep) ?: return@synchronized false
            connection.prepareStatement("UPDATE two_step SET last_step = ? WHERE user_id = ?").use { ps ->
                ps.setLong(1, step); ps.setString(2, userId); ps.executeUpdate()
            }
            return@synchronized true
        }
        val normalized = normalizeRecoveryCode(trimmed)
        if (normalized.length != 8) return@synchronized false
        connection.prepareStatement(
            "UPDATE two_step_recovery SET used_at = ? WHERE user_id = ? AND code_hash = ? AND used_at IS NULL"
        ).use { ps ->
            ps.setLong(1, now); ps.setString(2, userId); ps.setString(3, recoveryHash(userId, normalized))
            ps.executeUpdate() == 1
        }
    }

    /** Replaces all recovery codes (after a correct code). */
    fun regenerateRecoveryCodes(userId: String, code: String, now: Long = System.currentTimeMillis()): List<String> = synchronized(lock) {
        if (!verify(userId, code, now)) throw InvalidTwoStepCodeException()
        newRecoveryCodes(userId)
    }

    /** Turns it off (after a correct code). */
    fun disable(userId: String, code: String, now: Long = System.currentTimeMillis()) = synchronized(lock) {
        if (!verify(userId, code, now)) throw InvalidTwoStepCodeException()
        remove(userId)
    }

    /** Removes everything for this person: an admin's reset, or the account being deleted. */
    fun remove(userId: String) = synchronized(lock) {
        for (table in listOf("two_step", "two_step_recovery", "two_step_challenges")) {
            connection.prepareStatement("DELETE FROM $table WHERE user_id = ?").use { ps -> ps.setString(1, userId); ps.executeUpdate() }
        }
    }

    /** After a correct emailed code: a short-lived ticket for the second step. */
    fun createChallenge(userId: String, now: Long = System.currentTimeMillis()): String = synchronized(lock) {
        connection.prepareStatement("DELETE FROM two_step_challenges WHERE expires_at < ?").use { ps -> ps.setLong(1, now); ps.executeUpdate() }
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        connection.prepareStatement(
            "INSERT INTO two_step_challenges (challenge_hash, user_id, expires_at, attempts) VALUES (?, ?, ?, 0)"
        ).use { ps ->
            ps.setString(1, mac("challenge:$token")); ps.setString(2, userId); ps.setLong(3, now + CHALLENGE_TTL_MS)
            ps.executeUpdate()
        }
        token
    }

    /** The second step. Returns the user id; the ticket is used up. Wrong codes count against it. */
    fun completeChallenge(challenge: String, code: String, now: Long = System.currentTimeMillis()): String = synchronized(lock) {
        if (challenge.length !in 20..200) throw AuthException("challenge_expired")
        val hash = mac("challenge:$challenge")
        val (userId, expiresAt, attempts) = connection.prepareStatement(
            "SELECT user_id, expires_at, attempts FROM two_step_challenges WHERE challenge_hash = ?"
        ).use { ps ->
            ps.setString(1, hash)
            ps.executeQuery().use { rs -> if (rs.next()) Triple(rs.getString(1), rs.getLong(2), rs.getInt(3)) else null }
        } ?: throw AuthException("challenge_expired")
        if (now > expiresAt || attempts >= MAX_CHALLENGE_ATTEMPTS) throw AuthException("challenge_expired")
        if (!verify(userId, code, now)) {
            connection.prepareStatement("UPDATE two_step_challenges SET attempts = attempts + 1 WHERE challenge_hash = ?").use { ps ->
                ps.setString(1, hash); ps.executeUpdate()
            }
            throw AuthException("invalid_code")
        }
        connection.prepareStatement("DELETE FROM two_step_challenges WHERE challenge_hash = ?").use { ps -> ps.setString(1, hash); ps.executeUpdate() }
        userId
    }

    private fun row(userId: String): Triple<ByteArray, Boolean, Long>? =
        connection.prepareStatement("SELECT secret_enc, enabled, last_step FROM two_step WHERE user_id = ?").use { ps ->
            ps.setString(1, userId)
            ps.executeQuery().use { rs -> if (rs.next()) Triple(decrypt(rs.getString(1)), rs.getInt(2) == 1, rs.getLong(3)) else null }
        }

    private fun newRecoveryCodes(userId: String): List<String> {
        connection.prepareStatement("DELETE FROM two_step_recovery WHERE user_id = ?").use { ps -> ps.setString(1, userId); ps.executeUpdate() }
        val codes = List(RECOVERY_CODE_COUNT) {
            val raw = (1..8).map { RECOVERY_ALPHABET[random.nextInt(RECOVERY_ALPHABET.length)] }.joinToString("")
            "${raw.take(4)}-${raw.drop(4)}"
        }
        connection.prepareStatement("INSERT OR IGNORE INTO two_step_recovery (user_id, code_hash, used_at) VALUES (?, ?, NULL)").use { ps ->
            for (c in codes) {
                ps.setString(1, userId); ps.setString(2, recoveryHash(userId, normalizeRecoveryCode(c))); ps.executeUpdate()
            }
        }
        return codes
    }

    private fun recoveryHash(userId: String, normalized: String) = mac("recovery:$userId:$normalized")

    private fun mac(value: String): String {
        val m = Mac.getInstance("HmacSHA256").apply { init(macKey) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(m.doFinal(value.toByteArray()))
    }

    private fun encrypt(plain: ByteArray): String {
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, aesKey, GCMParameterSpec(128, iv)) }
        return Base64.getEncoder().encodeToString(iv + cipher.doFinal(plain))
    }

    private fun decrypt(stored: String): ByteArray {
        val bytes = Base64.getDecoder().decode(stored)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            .apply { init(Cipher.DECRYPT_MODE, aesKey, GCMParameterSpec(128, bytes, 0, 12)) }
        return cipher.doFinal(bytes, 12, bytes.size - 12)
    }

    private fun derive(secret: String, purpose: String): ByteArray {
        val m = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret.toByteArray(), "HmacSHA256")) }
        return m.doFinal(purpose.toByteArray())
    }
}
