package com.velox.ai.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [ChatMessageEntity::class, WorkflowEntity::class, LiveSessionEntity::class, LiveTurnEntity::class],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun chatMessageDao(): ChatMessageDao
    abstract fun workflowDao(): WorkflowDao
    abstract fun liveSessionDao(): LiveSessionDao

    companion object {
        /** v1 → v2: Live sessions are added; the existing chat history is kept untouched. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS live_sessions (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, startedAt INTEGER NOT NULL, endedAt INTEGER, " +
                        "title TEXT NOT NULL, turnCount INTEGER NOT NULL, model TEXT NOT NULL, endReason TEXT NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_live_sessions_startedAt ON live_sessions (startedAt)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS live_turns (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, sessionId INTEGER NOT NULL, role TEXT NOT NULL, " +
                        "content TEXT NOT NULL, kind TEXT NOT NULL, at INTEGER NOT NULL, " +
                        "FOREIGN KEY (sessionId) REFERENCES live_sessions (id) ON UPDATE NO ACTION ON DELETE CASCADE)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_live_turns_sessionId ON live_turns (sessionId)")
            }
        }
    }
}
