package com.velox.ai.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Role of the author of a chat entry. */
object ChatRole {
    const val USER = "user"
    const val MODEL = "model"
    const val TOOL = "tool"
}

/** Visual kind of a chat entry (drives how the bubble is rendered). */
object ChatKind {
    const val TEXT = "text"
    const val TOOL_CALL = "tool_call"
    const val TOOL_RESULT = "tool_result"
    const val ERROR = "error"
}

/**
 * One row in the Smart Chat timeline. Tool calls / results are stored too so the
 * "step-by-step agent execution log" survives process death.
 */
/** Kind of a row inside a saved Live session. */
object LiveKind {
    const val TEXT = "text"
    const val TOOL_CALL = "tool_call"
    const val TOOL_RESULT = "tool_result"
    const val SYSTEM = "system"
}

/**
 * One realtime (Live API) voice conversation. The row is created the moment the session starts and
 * every sentence / reply is appended to [LiveTurnEntity] as soon as it exists – so the record is
 * complete even if the app is killed mid-conversation. [endedAt] is null while the session runs.
 */
@Entity(tableName = "live_sessions", indices = [Index("startedAt")])
data class LiveSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long = System.currentTimeMillis(),
    val endedAt: Long? = null,
    /** First thing the user said (falls back to a time stamp until then). */
    val title: String = "",
    val turnCount: Int = 0,
    val model: String = "",
    /** Why it ended: "user", "idle", "unavailable", "replaced" – empty while running. */
    val endReason: String = "",
)

/** One row of a Live session (user sentence, assistant reply, tool call / result, system note). */
@Entity(
    tableName = "live_turns",
    indices = [Index("sessionId")],
    foreignKeys = [ForeignKey(
        entity = LiveSessionEntity::class, parentColumns = ["id"], childColumns = ["sessionId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
data class LiveTurnEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val role: String,
    val content: String,
    val kind: String = LiveKind.TEXT,
    val at: Long = System.currentTimeMillis(),
)

@Entity(tableName = "messages", indices = [Index("timestamp")])
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val role: String,
    val content: String,
    val timestamp: Long = System.currentTimeMillis(),
    val kind: String = ChatKind.TEXT,
    val toolName: String? = null,
    /** Absolute path of an attached image copied into app-private storage (user messages only). */
    val attachmentPath: String? = null,
)

/**
 * A saved routine: "when I say X, replay these tool calls".
 * [stepsJson] is a JSON array of {"name": "...", "args": {...}} tool calls.
 */
@Entity(tableName = "workflows")
data class WorkflowEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val trigger: String,
    val stepsJson: String,
    val createdAt: Long = System.currentTimeMillis(),
    val lastUsedAt: Long? = null,
)
