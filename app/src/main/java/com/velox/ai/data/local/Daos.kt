package com.velox.ai.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface LiveSessionDao {
    @Query("SELECT * FROM live_sessions ORDER BY startedAt DESC")
    fun observeSessions(): Flow<List<LiveSessionEntity>>

    @Query("SELECT * FROM live_sessions WHERE id = :id")
    suspend fun getSession(id: Long): LiveSessionEntity?

    @Query("SELECT * FROM live_turns WHERE sessionId = :sessionId ORDER BY id ASC")
    fun observeTurns(sessionId: Long): Flow<List<LiveTurnEntity>>

    @Insert
    suspend fun insertSession(session: LiveSessionEntity): Long

    @Update
    suspend fun updateSession(session: LiveSessionEntity)

    @Insert
    suspend fun insertTurn(turn: LiveTurnEntity): Long

    /** Atomically appends a turn and bumps the session's counter (one Room transaction → one disk write). */
    @Transaction
    suspend fun appendTurn(sessionId: Long, turn: LiveTurnEntity) {
        insertTurn(turn.copy(sessionId = sessionId))
        bumpCount(sessionId)
    }

    @Query("UPDATE live_sessions SET turnCount = turnCount + 1 WHERE id = :id")
    suspend fun bumpCount(id: Long)

    @Query("UPDATE live_sessions SET title = :title WHERE id = :id AND (title = '' OR title LIKE 'Live session %')")
    suspend fun setTitleIfDefault(id: Long, title: String)

    /** Closes sessions that were left open by a crashed / killed process. */
    @Query("UPDATE live_sessions SET endedAt = :at, endReason = 'interrupted' WHERE endedAt IS NULL")
    suspend fun closeDangling(at: Long)

    @Query("UPDATE live_sessions SET model = :model WHERE id = :id")
    suspend fun setModel(id: Long, model: String)

    @Query("UPDATE live_sessions SET endedAt = :at, endReason = :reason WHERE id = :id")
    suspend fun end(id: Long, at: Long, reason: String)

    @Query("DELETE FROM live_sessions WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM live_sessions")
    suspend fun clear()
}

@Dao
interface ChatMessageDao {

    @Query("SELECT * FROM messages ORDER BY timestamp ASC, id ASC")
    fun observeAll(): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM messages ORDER BY timestamp DESC, id DESC LIMIT :limit")
    suspend fun getRecent(limit: Int): List<ChatMessageEntity>

    @Query("SELECT * FROM messages WHERE id = (SELECT MAX(id) FROM messages WHERE role = 'user')")
    suspend fun lastUserMessage(): ChatMessageEntity?

    @Query("SELECT * FROM messages WHERE timestamp >= :since AND kind IN ('tool_call') ORDER BY id ASC")
    suspend fun toolCallsSince(since: Long): List<ChatMessageEntity>

    @Insert
    suspend fun insert(message: ChatMessageEntity): Long

    @Update
    suspend fun update(message: ChatMessageEntity)

    @Query("DELETE FROM messages")
    suspend fun clear()
}

@Dao
interface WorkflowDao {

    @Query("SELECT * FROM workflows ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<WorkflowEntity>>

    @Query("SELECT * FROM workflows")
    suspend fun getAll(): List<WorkflowEntity>

    @Insert
    suspend fun insert(workflow: WorkflowEntity): Long

    @Update
    suspend fun update(workflow: WorkflowEntity)

    @Delete
    suspend fun delete(workflow: WorkflowEntity)

    @Query("UPDATE workflows SET lastUsedAt = :time WHERE id = :id")
    suspend fun markUsed(id: Long, time: Long = System.currentTimeMillis())
}
