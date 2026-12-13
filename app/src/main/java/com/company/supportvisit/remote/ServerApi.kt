package com.company.supportvisit.remote

import com.company.supportvisit.graph.GraphException
import com.company.supportvisit.graph.GraphHttp
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File

/** One page of changes from the server. */
data class ChangesPage(val items: List<JSONObject>, val cursor: Long, val hasMore: Boolean)

/** Info about the signed-in caller, as the server sees it. */
data class ServerIdentity(
    val tenantId: String,
    val email: String,
    val userId: String = "",
    val role: String = "TECHNICIAN",
    val plan: String = "FREE",
    val memberCount: Int = 1,
    /** This person has 2-step verification on. */
    val twoStep: Boolean = false,
    /** Their company requires 2-step verification for everyone. */
    val twoStepRequired: Boolean = false
)

/** The result of the emailed-code step. */
sealed class SignInStep {
    data class SignedIn(val token: String, val email: String) : SignInStep()

    /** 2-step verification is on: a code from the authenticator app is needed for [challenge]. */
    data class TwoStepNeeded(val challenge: String, val email: String) : SignInStep()
}

/** Where the signed-in person stands with 2-step verification. */
data class TwoStepStatus(val enabled: Boolean, val recoveryCodesLeft: Int, val requiredByCompany: Boolean)

/** A new authenticator secret: [secret] to type in, [uri] for the QR code. */
data class TwoStepSetup(val secret: String, val uri: String)

/**
 * Client for the Support Visit server (see /server). [token] is the session token from email
 * sign-in (empty for the sign-in calls). Errors use GraphException (HTTP status + body).
 */
class ServerApi(baseUrl: String, private val token: String) {

    private val base = baseUrl.trimEnd('/')
    private val jsonType = "application/json".toMediaType()

    fun me(): ServerIdentity {
        val json = getJson("$base/api/v1/me")
        return ServerIdentity(
            tenantId = json.optString("tenantId"),
            email = json.optString("email"),
            userId = json.optString("userId"),
            role = json.optString("role", "TECHNICIAN"),
            plan = json.optString("plan", "FREE"),
            memberCount = json.optInt("memberCount", 1),
            twoStep = json.optBoolean("twoStep", false),
            twoStepRequired = json.optBoolean("twoStepRequired", false)
        )
    }

    // region Sign-in

    fun startSignIn(email: String, language: String) {
        send("POST", "$base/api/v1/auth/start", JSONObject().put("email", email).put("lang", language))
    }

    /** Checks the emailed code: signed in, or a second step is needed. */
    fun verifySignIn(email: String, code: String): SignInStep {
        val json = JSONObject(send("POST", "$base/api/v1/auth/verify", JSONObject().put("email", email).put("code", code)))
        val signedInAs = json.optString("email", email)
        return if (json.optBoolean("twoStepRequired", false)) {
            SignInStep.TwoStepNeeded(json.getString("challenge"), signedInAs)
        } else {
            SignInStep.SignedIn(json.getString("token"), signedInAs)
        }
    }

    /** The second step: an authenticator or recovery code. Returns the session token and email. */
    fun completeTwoStep(challenge: String, code: String): Pair<String, String> {
        val json = JSONObject(send("POST", "$base/api/v1/auth/two-step", JSONObject().put("challenge", challenge).put("code", code)))
        return json.getString("token") to json.optString("email")
    }

    fun signOut() {
        send("POST", "$base/api/v1/auth/logout", JSONObject())
    }

    /**
     * Where the signed-in person stands: in a company (200), not yet (409, with any invitations)
     * or removed (403). Returns the HTTP status and the JSON body.
     */
    fun membership(): Pair<Int, JSONObject> {
        val request = Request.Builder().url("$base/api/v1/me").header("Authorization", "Bearer $token").get().build()
        return GraphHttp.client.newCall(request).execute().use { r ->
            r.code to (runCatching { JSONObject(r.body?.string().orEmpty()) }.getOrDefault(JSONObject()))
        }
    }

    fun acceptInvite(tenantId: String) {
        send("POST", "$base/api/v1/me/invites/${seg(tenantId)}/accept", JSONObject())
    }

    /** Starts a new company with the signed-in person as its admin. */
    fun createCompany(name: String) {
        send("POST", "$base/api/v1/companies", JSONObject().put("name", name))
    }

    fun setMyName(name: String) {
        send("PUT", "$base/api/v1/me/name", JSONObject().put("name", name))
    }

    // endregion

    // region 2-step verification

    fun twoStepStatus(): TwoStepStatus {
        val json = getJson("$base/api/v1/me/two-step")
        return TwoStepStatus(
            enabled = json.optBoolean("enabled", false),
            recoveryCodesLeft = json.optInt("recoveryCodesLeft", 0),
            requiredByCompany = json.optBoolean("requiredByCompany", false)
        )
    }

    fun startTwoStepSetup(): TwoStepSetup {
        val json = JSONObject(send("POST", "$base/api/v1/me/two-step/setup", JSONObject()))
        return TwoStepSetup(json.getString("secret"), json.getString("uri"))
    }

    /** Turns it on with a code from the app. Returns the recovery codes (shown once). */
    fun enableTwoStep(code: String): List<String> =
        strings(JSONObject(send("POST", "$base/api/v1/me/two-step/enable", JSONObject().put("code", code))), "recoveryCodes")

    fun disableTwoStep(code: String) {
        send("POST", "$base/api/v1/me/two-step/disable", JSONObject().put("code", code))
    }

    fun newRecoveryCodes(code: String): List<String> =
        strings(JSONObject(send("POST", "$base/api/v1/me/two-step/recovery-codes", JSONObject().put("code", code))), "recoveryCodes")

    /** Admin: require 2-step verification for everyone in the company. */
    fun setCompanyRequiresTwoStep(required: Boolean) {
        send("PUT", "$base/api/v1/company/two-step", JSONObject().put("required", required))
    }

    /** Admin: someone lost their phone; they set 2-step verification up again. */
    fun resetMemberTwoStep(userId: String) = send("DELETE", "$base/api/v1/members/${seg(userId)}/two-step", null)

    private fun strings(json: JSONObject, key: String): List<String> {
        val a = json.optJSONArray(key) ?: return emptyList()
        return (0 until a.length()).map { a.getString(it) }
    }

    // endregion

    // region Email (sent by the server from its own address)

    /** Emails the visit's uploaded report.pdf. */
    fun emailVisit(visitId: String, to: List<String>, subject: String, body: String, fileName: String) {
        send(
            "POST", "$base/api/v1/visits/${seg(visitId)}/email",
            JSONObject().put("to", org.json.JSONArray(to)).put("subject", subject).put("body", body).put("fileName", fileName)
        )
    }

    fun emailReport(to: List<String>, subject: String, body: String, attachments: List<Pair<File, String>>) {
        val list = org.json.JSONArray()
        attachments.forEach { (file, type) ->
            list.put(
                JSONObject().put("name", file.name).put("contentType", type)
                    .put("data", android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP))
            )
        }
        send(
            "POST", "$base/api/v1/reports/email",
            JSONObject().put("to", org.json.JSONArray(to)).put("subject", subject).put("body", body).put("attachments", list)
        )
    }

    // endregion

    // region Team and company

    fun members(): List<JSONObject> = items(getJson("$base/api/v1/members"))

    fun invites(): List<JSONObject> = items(getJson("$base/api/v1/members/invites"))

    /** Returns true if the invitation email went out. */
    fun invite(email: String, role: String, language: String): Boolean =
        JSONObject(send("POST", "$base/api/v1/members/invites", JSONObject().put("email", email).put("role", role).put("lang", language)))
            .optBoolean("emailed")

    fun cancelInvite(email: String) = send("DELETE", "$base/api/v1/members/invites/${seg(email)}", null)

    fun removedMembers(): List<JSONObject> = items(getJson("$base/api/v1/members/removed"))

    fun setRole(userId: String, role: String) {
        send("PUT", "$base/api/v1/members/${seg(userId)}/role", JSONObject().put("role", role))
    }

    fun removeMember(userId: String) = send("DELETE", "$base/api/v1/members/${seg(userId)}", null)

    fun restoreMember(userId: String) = send("POST", "$base/api/v1/members/${seg(userId)}/restore", JSONObject())

    fun company(): JSONObject = getJson("$base/api/v1/company")

    fun putCompany(changes: JSONObject): JSONObject = JSONObject(send("PUT", "$base/api/v1/company", changes))

    fun uploadLogo(file: File) {
        val request = Request.Builder().url("$base/api/v1/company/logo")
            .put(file.asRequestBody("image/png".toMediaType())).build()
        GraphHttp.execute(request, token)
    }

    /** Downloads the company logo into [target]; false if there is none. */
    // region Receipts (private to the person who added them)

    fun receiptChanges(since: Long) = changes("receipts", since)

    fun putReceipt(json: JSONObject) = put("receipts", json)

    fun deleteReceipt(id: String) = send("DELETE", "$base/api/v1/receipts/${seg(id)}", null)

    fun uploadReceiptImage(id: String, file: File) {
        val request = Request.Builder()
            .url("$base/api/v1/receipts/${seg(id)}/image")
            .put(file.asRequestBody("image/jpeg".toMediaType()))
            .build()
        GraphHttp.execute(request, token)
    }

    /** Downloads a receipt's photo (from another phone). False when the server has none. */
    fun downloadReceiptImage(id: String, target: File): Boolean {
        val request = Request.Builder().url("$base/api/v1/receipts/${seg(id)}/image")
            .header("Authorization", "Bearer $token").get().build()
        return GraphHttp.client.newCall(request).execute().use { r ->
            if (!r.isSuccessful) return@use false
            target.parentFile?.mkdirs()
            val temp = File(target.parentFile, target.name + ".part")
            r.body?.byteStream()?.use { input -> temp.outputStream().use { input.copyTo(it) } }
            temp.renameTo(target)
        }
    }

    // endregion

    fun downloadLogo(target: File): Boolean {
        val request = Request.Builder().url("$base/api/v1/company/logo")
            .header("Authorization", "Bearer $token").get().build()
        return GraphHttp.client.newCall(request).execute().use { r ->
            if (!r.isSuccessful) return@use false
            target.parentFile?.mkdirs()
            r.body?.byteStream()?.use { input -> target.outputStream().use { input.copyTo(it) } }
            true
        }
    }

    fun sendCrash(report: JSONObject) = send("POST", "$base/api/v1/crashes", report)

    fun sendEvents(names: List<String>) = send("POST", "$base/api/v1/events", JSONObject().put("events", org.json.JSONArray(names)))

    fun taskChanges(since: Long) = changes("tasks", since)

    fun putTask(json: JSONObject) = put("tasks", json)

    /** Deletes a task for everyone (its creator or a manager/admin). */
    fun deleteTask(id: String) = send("DELETE", "$base/api/v1/tasks/${seg(id)}", null)

    private fun items(json: JSONObject): List<JSONObject> {
        val a = json.optJSONArray("items") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    private fun seg(value: String) = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun send(method: String, url: String, body: JSONObject?): String {
        val requestBody = body?.toString()?.toRequestBody(jsonType)
        val request = Request.Builder().url(url).method(method, requestBody ?: if (method == "DELETE") null else ByteArray(0).toRequestBody(null)).build()
        return GraphHttp.execute(request, token)
    }

    // endregion

    /** Pending account deletion for the signed-in user, if any. */
    fun deletionStatus(): com.company.supportvisit.account.DeletionStatus {
        val json = getJson("$base/api/v1/me/deletion")
        return com.company.supportvisit.account.DeletionStatus(
            pending = json.optBoolean("pending"),
            purgeAt = if (json.isNull("purgeAt")) null else json.optLong("purgeAt")
        )
    }

    /** Schedules the signed-in user's account for deletion; returns when it will be purged. */
    fun requestDeletion(keepShared: Boolean): Long {
        val request = Request.Builder()
            .url("$base/api/v1/me/deletion")
            .post(JSONObject().put("keepShared", keepShared).toString().toRequestBody(jsonType))
            .build()
        return JSONObject(GraphHttp.execute(request, token)).optLong("purgeAt")
    }

    fun cancelDeletion() {
        GraphHttp.execute(Request.Builder().url("$base/api/v1/me/deletion").delete().build(), token)
    }

    fun visitChanges(since: Long) = changes("visits", since)

    fun clientChanges(since: Long) = changes("clients", since)

    fun putVisit(json: JSONObject) = put("visits", json)

    fun putClient(json: JSONObject) = put("clients", json)

    /** Uploads a file for a visit (overwrites) and returns its server URL. */
    fun uploadVisitFile(visitId: String, name: String, file: File, contentType: String): String {
        val request = Request.Builder()
            .url(fileUrl(visitId, name))
            .put(file.asRequestBody(contentType.toMediaType()))
            .build()
        return JSONObject(GraphHttp.execute(request, token)).getString("url")
    }

    /** Turns a server file URL into a temporary link that opens without signing in. */
    fun temporaryLink(fileUrl: String): String {
        val request = Request.Builder().url("$fileUrl/link").post(ByteArray(0).toRequestBody(null)).build()
        return JSONObject(GraphHttp.execute(request, token)).getString("url")
    }

    fun isServerUrl(url: String?): Boolean = url != null && url.startsWith("$base/")

    private fun fileUrl(visitId: String, name: String) =
        "$base/api/v1/visits".toHttpUrl().newBuilder().addPathSegment(visitId).addPathSegment("files")
            .addPathSegment(name).build()

    private fun changes(kind: String, since: Long): ChangesPage {
        val json = getJson("$base/api/v1/$kind?since=$since")
        val items = json.optJSONArray("items")
        return ChangesPage(
            items = (0 until (items?.length() ?: 0)).mapNotNull { items!!.optJSONObject(it) },
            cursor = json.optLong("cursor", since),
            hasMore = json.optBoolean("hasMore", false)
        )
    }

    private fun put(kind: String, json: JSONObject): Long {
        val id = json.getString("id")
        val url = "$base/api/v1/$kind".toHttpUrl().newBuilder().addPathSegment(id).build()
        val request = Request.Builder().url(url).put(json.toString().toRequestBody(jsonType)).build()
        return JSONObject(GraphHttp.execute(request, token)).optLong("serverUpdatedAt")
    }

    private fun getJson(url: String): JSONObject = GraphHttp.getJson(url, token)

    companion object {
        /** Server unreachable or temporarily failing: worth retrying later. */
        fun isRetryable(e: Throwable) = e is java.io.IOException && (e !is GraphException || e.isRetryable)
    }
}
