package com.velox.ai.data.repo

import com.velox.ai.data.local.LiveKind
import com.velox.ai.data.local.LiveSessionDao
import com.velox.ai.data.local.LiveSessionEntity
import com.velox.ai.data.local.LiveTurnEntity
import kotlinx.coroutines.flow.Flow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Realtime store for Live (voice) sessions. Every method writes to the database the moment it is
 * called – a session started, a sentence heard, a reply spoken, a session ended are each on disk
 * immediately, independent of the app's lifecycle.
 */
@Singleton
class LiveSessionRepository @Inject constructor(private val dao: LiveSessionDao) {

    fun observeSessions(): Flow<List<LiveSessionEntity>> = dao.observeSessions()
    fun observeTurns(sessionId: Long): Flow<List<LiveTurnEntity>> = dao.observeTurns(sessionId)

    suspend fun session(id: Long): LiveSessionEntity? = dao.getSession(id)

    /** Opens a new session row and returns its id. */
    suspend fun begin(model: String): Long {
        dao.closeDangling(System.currentTimeMillis() - 1)
        return dao.insertSession(LiveSessionEntity(model = model, title = ""))
    }

    /** The first thing the user said becomes the title (only while the title is still unset). */
    suspend fun setTitleIfUnset(sessionId: Long, title: String) = dao.setTitleIfDefault(sessionId, title.take(80))

    suspend fun append(sessionId: Long, role: String, content: String, kind: String = LiveKind.TEXT) {
        if (content.isBlank()) return
        dao.appendTurn(sessionId, LiveTurnEntity(sessionId = sessionId, role = role, content = content.trim(), kind = kind))
    }

    suspend fun setModel(sessionId: Long, model: String) = dao.setModel(sessionId, model)
    /** Closes the session; a session in which nothing was said is removed instead of kept as an empty row. */
    suspend fun end(sessionId: Long, reason: String) {
        val existing = dao.getSession(sessionId) ?: return
        if (existing.turnCount == 0) dao.delete(sessionId) else dao.end(sessionId, System.currentTimeMillis(), reason)
    }
    suspend fun delete(sessionId: Long) = dao.delete(sessionId)
    suspend fun clear() = dao.clear()

    companion object {
        fun formatTime(at: Long): String = SimpleDateFormat("d MMM · HH:mm", Locale.getDefault()).format(Date(at))
        fun formatDuration(ms: Long): String {
            val s = ms / 1000
            return if (s < 60) "${s}s" else "${s / 60}m ${s % 60}s"
        }
    }
}
