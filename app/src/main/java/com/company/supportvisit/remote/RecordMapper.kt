package com.company.supportvisit.remote

import com.company.supportvisit.data.ClientEntity
import com.company.supportvisit.data.ReceiptScope
import com.company.supportvisit.data.ReceiptEntity
import com.company.supportvisit.data.ReceiptCategory
import com.company.supportvisit.data.JsonCodec
import com.company.supportvisit.data.SyncStatus
import com.company.supportvisit.data.TaskEntity
import com.company.supportvisit.data.VisitEntity
import com.company.supportvisit.data.VisitPhoto
import com.company.supportvisit.data.VisitType
import org.json.JSONArray
import org.json.JSONObject

/**
 * The JSON shape of visits and clients on the Support Visit server.
 * Field names are part of the server API: add fields freely, never rename them.
 * Pure functions (no Android or network) so they can be unit tested.
 */
object RecordMapper {

    fun visitToJson(v: VisitEntity): JSONObject = JSONObject()
        .put("id", v.id)
        .put("clientId", v.clientId ?: JSONObject.NULL)
        .put("clientName", v.clientName)
        .put("clientEmail", v.clientEmail)
        .put("visitDate", v.visitDate)
        .put("startTime", v.startTime)
        .put("endTime", v.endTime)
        .put("visitType", v.type.key)
        .put("workDescription", v.workDescription)
        .put("technicianEmail", v.technicianEmail ?: JSONObject.NULL)
        .put("pdfUrl", v.pdfLink ?: JSONObject.NULL)
        .put("photoUrls", JSONArray(v.photos.mapNotNull { it.remoteUrl }))
        .put("parts", JSONArray(JsonCodec.partsToJson(v.parts)))
        .put("syncStatus", v.syncStatus.name)
        .put("createdAt", v.createdAt)
        .put("updatedAt", v.updatedAt)
        .put("breakMinutes", v.breakMinutes)
        .put("billableMinutesOverride", v.billableMinutesOverride ?: JSONObject.NULL)
        .put("hourlyRate", v.hourlyRate ?: JSONObject.NULL)

    /** Builds a visit pulled from the server; returns null if it has no id. */
    fun jsonToVisit(json: JSONObject): VisitEntity? {
        val id = json.optString("id").ifBlank { return null }
        val photoUrls = json.optJSONArray("photoUrls")
        return VisitEntity(
            id = id,
            clientName = json.optString("clientName"),
            clientEmail = json.optString("clientEmail"),
            visitDate = json.optString("visitDate"),
            startTime = json.optString("startTime"),
            endTime = json.optString("endTime"),
            workDescription = json.optString("workDescription"),
            technicianEmail = json.optStringOrNull("technicianEmail"),
            pdfLink = json.optStringOrNull("pdfUrl"),
            syncStatus = runCatching { SyncStatus.valueOf(json.optString("syncStatus")) }.getOrDefault(SyncStatus.EMAILED),
            createdAt = json.optLong("createdAt", 0L),
            updatedAt = json.optLong("updatedAt", 0L),
            clientId = json.optStringOrNull("clientId"),
            visitType = VisitType.fromKey(json.optString("visitType")).key,
            photos = (0 until (photoUrls?.length() ?: 0)).map { VisitPhoto(remoteUrl = photoUrls!!.getString(it)) },
            parts = JsonCodec.partsFromJson(json.optJSONArray("parts")?.toString()),
            remoteDirty = false,
            ownedLocally = false,
            breakMinutes = json.optInt("breakMinutes", 0),
            billableMinutesOverride = json.optIntOrNull("billableMinutesOverride"),
            hourlyRate = json.optDoubleOrNull("hourlyRate")
        )
    }

    fun clientToJson(c: ClientEntity): JSONObject = JSONObject()
        .put("id", c.id)
        .put("name", c.name)
        .put("contactPerson", c.contactPerson)
        .put("email", c.email)
        .put("phone", c.phone)
        .put("address", c.address)
        .put("hourlyRate", c.hourlyRate ?: JSONObject.NULL)
        .put("notes", c.notes)
        .put("monthlyHoursAllowance", c.monthlyHoursAllowance ?: JSONObject.NULL)
        .put("updatedAt", c.updatedAt)

    fun jsonToClient(json: JSONObject): ClientEntity? {
        val id = json.optString("id").ifBlank { return null }
        return ClientEntity(
            id = id,
            name = json.optString("name"),
            contactPerson = json.optString("contactPerson"),
            email = json.optString("email"),
            phone = json.optString("phone"),
            address = json.optString("address"),
            hourlyRate = json.optDoubleOrNull("hourlyRate"),
            monthlyHoursAllowance = json.optDoubleOrNull("monthlyHoursAllowance"),
            notes = json.optString("notes"),
            remoteDirty = false,
            updatedAt = json.optLong("updatedAt", 0L)
        )
    }

    // Receipts: owner and photo path stay on the phone (the server knows who added it).
    fun receiptToJson(r: ReceiptEntity, hasImage: Boolean): JSONObject = JSONObject()
        .put("id", r.id)
        .put("scope", r.scope.name)
        .put("date", r.date)
        .put("vendor", r.vendor)
        .put("vendorTaxId", r.vendorTaxId)
        .put("category", r.category.name)
        .put("total", r.total)
        .put("vat", r.vat)
        .put("currency", r.currency)
        .put("description", r.description)
        .put("clientId", r.clientId ?: JSONObject.NULL)
        .put("hasImage", hasImage)
        .put("createdAt", r.createdAt)
        .put("updatedAt", r.updatedAt)

    fun jsonToReceipt(json: JSONObject): ReceiptEntity? {
        val id = json.optString("id").ifBlank { return null }
        val date = json.optString("date").ifBlank { return null }
        return ReceiptEntity(
            id = id,
            scope = ReceiptScope.entries.firstOrNull { it.name == json.optString("scope") } ?: ReceiptScope.COMPANY,
            date = date,
            vendor = json.optString("vendor"),
            vendorTaxId = json.optString("vendorTaxId"),
            category = ReceiptCategory.entries.firstOrNull { it.name == json.optString("category") } ?: ReceiptCategory.OTHER,
            total = json.optDouble("total", 0.0),
            vat = json.optDouble("vat", 0.0),
            currency = json.optString("currency", "ILS").ifBlank { "ILS" },
            description = json.optString("description"),
            clientId = json.optString("clientId").takeIf { it.isNotBlank() && it != "null" },
            hasRemoteImage = json.optBoolean("hasImage", false),
            createdAt = json.optLong("createdAt", 0L),
            updatedAt = json.optLong("updatedAt", 0L),
            remoteDirty = false
        )
    }

    fun taskToJson(t: TaskEntity): JSONObject = JSONObject()
        .put("id", t.id)
        .put("title", t.title)
        .put("notes", t.notes)
        .put("dueDate", t.dueDate ?: JSONObject.NULL)
        .put("clientId", t.clientId ?: JSONObject.NULL)
        .put("assigneeId", t.assigneeId ?: JSONObject.NULL)
        .put("assigneeName", t.assigneeName ?: JSONObject.NULL)
        .put("createdById", t.createdById ?: JSONObject.NULL)
        .put("createdByName", t.createdByName ?: JSONObject.NULL)
        .put("done", t.done)
        .put("doneAt", t.doneAt ?: JSONObject.NULL)
        .put("createdAt", t.createdAt)
        .put("updatedAt", t.updatedAt)
        .put("timeEntries", JsonCodec.timeEntriesToJsonArray(t.timeEntries))

    fun jsonToTask(json: JSONObject): TaskEntity? {
        val id = json.optString("id").ifBlank { return null }
        return TaskEntity(
            id = id,
            title = json.optString("title"),
            notes = json.optString("notes"),
            dueDate = json.optStringOrNull("dueDate"),
            clientId = json.optStringOrNull("clientId"),
            assigneeId = json.optStringOrNull("assigneeId"),
            assigneeName = json.optStringOrNull("assigneeName"),
            createdById = json.optStringOrNull("createdById"),
            createdByName = json.optStringOrNull("createdByName"),
            done = json.optBoolean("done"),
            doneAt = if (!json.has("doneAt") || json.isNull("doneAt")) null else json.optLong("doneAt"),
            createdAt = json.optLong("createdAt", 0L),
            updatedAt = json.optLong("updatedAt", 0L),
            remoteDirty = false,
            timeEntries = JsonCodec.timeEntriesFromJsonArray(json.optJSONArray("timeEntries"))
        )
    }

    private fun JSONObject.optDoubleOrNull(name: String): Double? =
        if (!has(name) || isNull(name)) null else optDouble(name).takeUnless { it.isNaN() }

    private fun JSONObject.optIntOrNull(name: String): Int? =
        if (!has(name) || isNull(name)) null else optInt(name)

    private fun JSONObject.optStringOrNull(name: String): String? =
        if (isNull(name)) null else optString(name).ifBlank { null }
}
