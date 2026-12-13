package com.company.supportvisit.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Company expenses and personal expenses never mix: separate lists, totals and reports. */
enum class ReceiptScope { COMPANY, PERSONAL }

/** Expense categories for the accountant. Stored by name. */
enum class ReceiptCategory {
    FUEL, PARTS, TOOLS, SOFTWARE, PHONE, OFFICE, MEALS, TRAVEL, SERVICES, OTHER
}

/**
 * A scanned receipt. Private to the person who added it: the server sends it only to them.
 * Added in database version 6.
 */
@Entity(tableName = "receipts", indices = [Index("date"), Index("scope"), Index("vendorTaxId")])
data class ReceiptEntity(
    @PrimaryKey val id: String,
    /** Server user id of the person who added it ("" if added before joining a company). */
    val ownerId: String = "",
    val scope: ReceiptScope = ReceiptScope.COMPANY,
    /** ISO yyyy-MM-dd. */
    val date: String,
    val vendor: String = "",
    /** Israeli business number (ח.פ. / ע.מ.), 9 digits, or "". */
    val vendorTaxId: String = "",
    val category: ReceiptCategory = ReceiptCategory.OTHER,
    /** Amount paid, VAT included. */
    val total: Double = 0.0,
    /** VAT included in [total] (0 when none). */
    val vat: Double = 0.0,
    val currency: String = "ILS",
    val description: String = "",
    val clientId: String? = null,
    /** The photo on this phone (null until downloaded on another phone). */
    val imagePath: String? = null,
    /** The server has the photo. */
    val hasRemoteImage: Boolean = false,
    /** Deleted on this phone; the server hasn't been told yet. Hidden everywhere. */
    val deleted: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val remoteDirty: Boolean = true
) {
    val net: Double get() = total - vat
}

@Dao
interface ReceiptDao {

    @Query(
        "SELECT * FROM receipts WHERE deleted = 0 AND scope = :scope AND date >= :from AND date <= :to " +
            "AND (ownerId = :owner OR ownerId = '') ORDER BY date DESC, createdAt DESC"
    )
    fun observe(scope: ReceiptScope, from: String, to: String, owner: String): Flow<List<ReceiptEntity>>

    @Query(
        "SELECT * FROM receipts WHERE deleted = 0 AND scope = :scope AND date >= :from AND date <= :to " +
            "AND (ownerId = :owner OR ownerId = '') ORDER BY date, createdAt"
    )
    suspend fun get(scope: ReceiptScope, from: String, to: String, owner: String): List<ReceiptEntity>

    @Query("SELECT * FROM receipts WHERE id = :id")
    suspend fun getById(id: String): ReceiptEntity?

    /** The last receipt from this business: its name and category fill in the next one. */
    @Query("SELECT * FROM receipts WHERE vendorTaxId = :taxId AND deleted = 0 AND vendor != '' ORDER BY updatedAt DESC LIMIT 1")
    suspend fun latestForTaxId(taxId: String): ReceiptEntity?

    @Query("SELECT DISTINCT vendor FROM receipts WHERE deleted = 0 AND vendor != '' ORDER BY vendor COLLATE NOCASE")
    suspend fun vendors(): List<String>

    @Query("SELECT * FROM receipts WHERE remoteDirty = 1")
    suspend fun getRemoteDirty(): List<ReceiptEntity>

    /** Photos the server has that this phone doesn't (added on another phone). */
    @Query("SELECT * FROM receipts WHERE deleted = 0 AND hasRemoteImage = 1 AND imagePath IS NULL LIMIT :limit")
    suspend fun missingImages(limit: Int): List<ReceiptEntity>

    @Upsert
    suspend fun upsert(receipt: ReceiptEntity)

    @Query("DELETE FROM receipts WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("UPDATE receipts SET remoteDirty = 0, hasRemoteImage = :hasImage WHERE id = :id AND updatedAt = :pushedUpdatedAt")
    suspend fun markRemoteSynced(id: String, pushedUpdatedAt: Long, hasImage: Boolean)

    @Query("UPDATE receipts SET imagePath = :path WHERE id = :id")
    suspend fun setImagePath(id: String, path: String)
}
