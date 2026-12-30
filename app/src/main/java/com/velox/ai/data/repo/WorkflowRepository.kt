package com.velox.ai.data.repo

import com.velox.ai.data.local.WorkflowDao
import com.velox.ai.data.local.WorkflowEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

/** A single recorded tool call inside a routine. */
@Serializable
data class ToolCallSpec(val name: String, val args: JsonObject = JsonObject(emptyMap()))

@Singleton
class WorkflowRepository @Inject constructor(
    private val dao: WorkflowDao,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val listSerializer = ListSerializer(ToolCallSpec.serializer())

    fun observeAll(): Flow<List<WorkflowEntity>> = dao.observeAll()

    suspend fun getAll(): List<WorkflowEntity> = dao.getAll()

    suspend fun save(name: String, trigger: String, steps: List<ToolCallSpec>): Long =
        dao.insert(WorkflowEntity(name = name, trigger = trigger, stepsJson = encode(steps)))

    suspend fun delete(workflow: WorkflowEntity) = dao.delete(workflow)

    suspend fun markUsed(id: Long) = dao.markUsed(id)

    fun decode(stepsJson: String): List<ToolCallSpec> =
        runCatching { json.decodeFromString(listSerializer, stepsJson) }.getOrDefault(emptyList())

    private fun encode(steps: List<ToolCallSpec>): String = json.encodeToString(listSerializer, steps)

    /**
     * Finds the routine whose trigger phrase appears in the spoken command.
     * Longer triggers win so "flashlight on" beats "flashlight" if both exist.
     */
    suspend fun match(command: String): WorkflowEntity? {
        val text = command.lowercase().trim()
        return dao.getAll()
            .filter { it.trigger.lowercase().isNotBlank() && text.contains(it.trigger.lowercase()) }
            .maxByOrNull { it.trigger.length }
    }
}
