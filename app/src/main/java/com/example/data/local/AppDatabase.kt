package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        BookEntity::class,
        BookmarkEntity::class,
        NoteEntity::class,
        NewsEntity::class,
        ChatSessionEntity::class,
        ChatMessageEntity::class
    ],
    version = 5,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun appDao(): AppDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN attachmentPath TEXT")
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN attachmentType TEXT")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS chat_sessions (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        title TEXT NOT NULL,
                        preview TEXT NOT NULL,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN sessionId INTEGER NOT NULL DEFAULT 0")

                // Preserve any existing real user conversation into session 1
                val cursor = db.query("SELECT text, timestamp FROM chat_messages WHERE isUser = 1 ORDER BY timestamp ASC LIMIT 1")
                var firstUserTitle: String? = null
                var createdTs = System.currentTimeMillis()
                if (cursor.moveToFirst()) {
                    firstUserTitle = cursor.getString(0)?.take(48)
                    createdTs = cursor.getLong(1)
                }
                cursor.close()

                if (!firstUserTitle.isNullOrBlank()) {
                    db.execSQL(
                        "INSERT INTO chat_sessions (id, title, preview, createdAt, updatedAt) VALUES (1, ?, ?, ?, ?)",
                        arrayOf<Any>(firstUserTitle, firstUserTitle, createdTs, System.currentTimeMillis())
                    )
                    db.execSQL("UPDATE chat_messages SET sessionId = 1 WHERE text NOT LIKE 'Hi! AssistIQ online hai.%'")
                } else {
                    db.execSQL("DELETE FROM chat_messages")
                }
            }
        }

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "on_study_database"
                )
                    .addMigrations(MIGRATION_3_4, MIGRATION_4_5)
                    .fallbackToDestructiveMigration(false)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
