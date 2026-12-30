package com.velox.ai.data.repo

import com.velox.ai.data.local.ChatMessageDao
import com.velox.ai.data.local.ChatMessageEntity
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/** Thin wrapper around the chat DAO. */
@Singleton
class ChatRepository @Inject constructor(
    private val dao: ChatMessageDao,
) {
    fun observeMessages(): Flow<List<ChatMessageEntity>> = dao.observeAll()

    suspend fun insert(message: ChatMessageEntity): Long = dao.insert(message)

    /** Most recent [limit] rows, oldest first (used to rebuild the model's context). */
    suspend fun recent(limit: Int = 24): List<ChatMessageEntity> = dao.getRecent(limit).asReversed()

    suspend fun lastUserMessage(): ChatMessageEntity? = dao.lastUserMessage()

    suspend fun clear() = dao.clear()
}
