package com.flair.personal.agent

import com.flair.personal.model.ModelCall
import com.flair.personal.model.ModelSettings
import com.flair.personal.model.ModelTurn
import com.flair.personal.model.ReasoningEffort
import java.time.ZonedDateTime
import org.json.JSONArray
import org.json.JSONObject

data class ConversationMessage(val role: String, val text: String)

internal data class SavedTurn(
    val turn: ModelTurn,
    val results: List<ToolResult?> = List(turn.calls.size) { null },
    val keys: List<String?> = List(turn.calls.size) { null }
)

class AgentCheckpoint internal constructor(
    internal val taskId: String,
    internal val startedAt: String,
    internal val modelIdentity: String,
    internal val prompt: String,
    internal val context: List<ConversationMessage>,
    internal val turns: List<SavedTurn>,
    val answer: String? = null,
    val status: String? = null
) {
    val hasPendingActions: Boolean get() = turns.lastOrNull()?.results?.any { it == null } == true

    fun toJson(): String = JSONObject()
        .put("version", 1)
        .put("taskId", taskId)
        .put("startedAt", startedAt)
        .put("modelIdentity", modelIdentity)
        .put("prompt", prompt)
        .put("context", JSONArray(context.map { JSONObject().put("role", it.role).put("text", it.text) }))
        .put("turns", JSONArray(turns.map(::encodeTurn)))
        .put("answer", answer ?: JSONObject.NULL)
        .put("status", status ?: JSONObject.NULL)
        .toString()

    internal fun withTurn(turn: SavedTurn): AgentCheckpoint =
        AgentCheckpoint(taskId, startedAt, modelIdentity, prompt, context, turns + turn)

    internal fun withResult(position: Int, result: ToolResult, key: String?): AgentCheckpoint {
        val last = turns.last()
        val results = last.results.toMutableList().apply { this[position] = result }
        val keys = last.keys.toMutableList().apply { this[position] = key }
        return AgentCheckpoint(taskId, startedAt, modelIdentity, prompt, context,
            turns.dropLast(1) + last.copy(results = results, keys = keys))
    }

    internal fun finish(answer: String, status: String): AgentCheckpoint =
        AgentCheckpoint(taskId, startedAt, modelIdentity, prompt, context, turns, answer, status)

    companion object {
        fun fromJson(json: String): AgentCheckpoint {
            val data = JSONObject(json)
            require(data.getInt("version") == 1) { "无法读取此版本的任务进度。" }
            return AgentCheckpoint(
                data.getString("taskId"), data.getString("startedAt"), data.getString("modelIdentity"),
                data.getString("prompt"),
                data.getJSONArray("context").objects().map { ConversationMessage(it.getString("role"), it.getString("text")) },
                data.getJSONArray("turns").objects().map(::decodeTurn),
                data.opt("answer") as? String,
                data.opt("status") as? String
            )
        }

        internal fun start(
            taskId: String,
            prompt: String,
            settings: ModelSettings,
            context: List<ConversationMessage>
        ): AgentCheckpoint = AgentCheckpoint(
            taskId, ZonedDateTime.now().toString(), identity(settings), prompt, context, emptyList()
        )

        internal fun identity(settings: ModelSettings): String =
            JSONArray(listOf(settings.protocol.name, settings.baseUrl.trim(), settings.model.trim(), settings.toolCalls))
                .apply { if (settings.reasoning != ReasoningEffort.AUTO) put(settings.reasoning.name) }.toString()

        private fun encodeTurn(record: SavedTurn): JSONObject = JSONObject()
            .put("text", record.turn.text)
            .put("native", record.turn.native)
            .put("calls", JSONArray(record.turn.calls.map { call ->
                JSONObject().put("id", call.id).put("name", call.name).put("arguments", call.arguments)
            }))
            .put("results", JSONArray(record.results.map { it?.toJson() ?: JSONObject.NULL }))
            .put("keys", JSONArray(record.keys.map { it ?: JSONObject.NULL }))

        private fun decodeTurn(item: JSONObject): SavedTurn {
            val calls = item.getJSONArray("calls").objects().map {
                ModelCall(it.getString("id"), it.getString("name"), it.getString("arguments"))
            }
            val results = item.getJSONArray("results")
            val keys = item.getJSONArray("keys")
            require(results.length() == calls.size && keys.length() == calls.size)
            return SavedTurn(
                ModelTurn(item.getString("text"), calls, item.getJSONArray("native")),
                calls.indices.map { index ->
                    results.optJSONObject(index)?.let {
                        ToolResult(it.getString("status"), it.getString("summary"), it.getJSONObject("data"))
                    }
                },
                calls.indices.map { index -> keys.opt(index) as? String }
            )
        }

        private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)
    }
}
