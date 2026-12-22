package com.knap43.journal.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [Entry::class, Attachment::class],
    version = 2,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class JournalDatabase : RoomDatabase() {
    abstract fun dao(): JournalDao

    companion object {
        fun create(context: Context): JournalDatabase =
            Room.databaseBuilder(context, JournalDatabase::class.java, "journal.db")
                .addMigrations(FILES)
                .build()

        /** Entries learn which file in the journal folder is theirs. */
        private val FILES = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE entries ADD COLUMN fileName TEXT")
                db.execSQL("ALTER TABLE entries ADD COLUMN fileStamp TEXT")
                db.execSQL("ALTER TABLE entries ADD COLUMN fileHash TEXT")
                db.execSQL("ALTER TABLE entries ADD COLUMN pending INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE entries ADD COLUMN extra TEXT NOT NULL DEFAULT ''")
            }
        }
    }
}
