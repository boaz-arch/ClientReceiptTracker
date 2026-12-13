package com.company.supportvisit.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(
    entities = [VisitEntity::class, DraftEntity::class, ClientEntity::class, TaskEntity::class, ReceiptEntity::class],
    version = 6,
    exportSchema = true,
    autoMigrations = [
        // v2: clients table; visit type, parts, photos, technician signature and server sync fields.
        AutoMigration(from = 1, to = 2),
        // v3: billing (break, billable override, hourly rate snapshot, client hours allowance).
        AutoMigration(from = 2, to = 3),
        // v4: tasks (to-do list).
        AutoMigration(from = 3, to = 4),
        // v5: time logged on tasks.
        AutoMigration(from = 4, to = 5),
        // v6: receipts (company and personal expenses).
        AutoMigration(from = 5, to = 6)
    ]
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun visitDao(): VisitDao

    abstract fun draftDao(): DraftDao

    abstract fun clientDao(): ClientDao

    abstract fun taskDao(): TaskDao

    abstract fun receiptDao(): ReceiptDao

    companion object {
        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "support_visits.db").build()
    }
}
