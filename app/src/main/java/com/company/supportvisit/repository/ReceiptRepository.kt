package com.company.supportvisit.repository

import android.content.Context
import com.company.supportvisit.data.ReceiptDao
import com.company.supportvisit.data.ReceiptEntity
import com.company.supportvisit.data.ReceiptScope
import com.company.supportvisit.team.TeamSession
import kotlinx.coroutines.flow.Flow
import java.io.File
import java.time.LocalDate
import java.util.UUID

/** A month or a whole year of receipts. */
data class ReceiptPeriod(val from: LocalDate, val to: LocalDate)

/**
 * Receipts on this phone (synced with the server, which keeps them private to their owner).
 * Lists only show the signed-in person's receipts.
 */
class ReceiptRepository(private val context: Context, private val dao: ReceiptDao) {

    private fun owner() = TeamSession.userId(context)

    /** Where receipt photos are kept. */
    fun imageDir(): File = File(context.filesDir, "receipts").apply { mkdirs() }

    fun observe(scope: ReceiptScope, period: ReceiptPeriod): Flow<List<ReceiptEntity>> =
        dao.observe(scope, period.from.toString(), period.to.toString(), owner())

    suspend fun get(scope: ReceiptScope, period: ReceiptPeriod): List<ReceiptEntity> =
        dao.get(scope, period.from.toString(), period.to.toString(), owner())

    suspend fun getById(id: String): ReceiptEntity? = dao.getById(id)?.takeIf { !it.deleted }

    suspend fun latestForTaxId(taxId: String): ReceiptEntity? = if (taxId.isBlank()) null else dao.latestForTaxId(taxId)

    suspend fun vendors(): List<String> = dao.vendors()

    /** Saves a new or edited receipt and marks it for upload. */
    suspend fun save(receipt: ReceiptEntity): ReceiptEntity {
        val existing = if (receipt.id.isBlank()) null else dao.getById(receipt.id)
        val saved = receipt.copy(
            id = receipt.id.ifBlank { newId() },
            ownerId = existing?.ownerId ?: receipt.ownerId.ifBlank { owner() },
            vendor = receipt.vendor.trim(),
            vendorTaxId = receipt.vendorTaxId.filter { it.isDigit() },
            description = receipt.description.trim(),
            createdAt = existing?.createdAt ?: receipt.createdAt,
            updatedAt = System.currentTimeMillis(),
            remoteDirty = true
        )
        dao.upsert(saved)
        return saved
    }

    /** Gone from this phone at once; the server is told on the next sync. */
    suspend fun delete(id: String) {
        val r = dao.getById(id) ?: return
        r.imagePath?.let { File(it).delete() }
        dao.upsert(r.copy(deleted = true, imagePath = null, remoteDirty = true, updatedAt = System.currentTimeMillis()))
    }

    // region Sync

    suspend fun getRemoteDirty(): List<ReceiptEntity> = dao.getRemoteDirty()

    suspend fun markRemoteSynced(r: ReceiptEntity, hasImage: Boolean) = dao.markRemoteSynced(r.id, r.updatedAt, hasImage)

    /** The server knows it's deleted (or never had it): forget it here. */
    suspend fun removeLocal(id: String) {
        dao.getById(id)?.imagePath?.let { File(it).delete() }
        dao.deleteById(id)
    }

    /** Applies receipts pulled from the server; edits not yet sent from this phone win. */
    suspend fun mergeRemote(remote: List<ReceiptEntity>) {
        val me = owner()
        remote.forEach { r ->
            val local = dao.getById(r.id)
            if (local != null && local.remoteDirty) return@forEach
            dao.upsert(
                r.copy(
                    ownerId = local?.ownerId?.ifBlank { me } ?: me,
                    imagePath = local?.imagePath,
                    remoteDirty = false
                )
            )
        }
    }

    suspend fun missingImages(limit: Int = 20): List<ReceiptEntity> = dao.missingImages(limit)

    suspend fun setImagePath(id: String, path: String) = dao.setImagePath(id, path)

    // endregion

    companion object {
        /** Ids the server accepts: letters, digits and dashes. */
        fun newId() = "rcpt-" + UUID.randomUUID().toString()
    }
}
