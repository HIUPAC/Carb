package com.flair.personal.model

import com.flair.personal.agent.ConversationMessage
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONObject

internal data class ModelCall(val id: String, val name: String, val arguments: String)

internal data class ModelUsage(val inputTokens: Long?, val outputTokens: Long?, val totalTokens: Long)
internal data class ModelTurn(
    val text: String,
    val calls: List<ModelCall>,
    val native: JSONArray,
    val usage: ModelUsage? = null
)

internal data class ModelHistory(val turn: ModelTurn, val outputs: List<String>)

internal data class ModelTool(val name: String, val description: String, val schema: JSONObject)

class ModelClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    internal suspend fun complete(
        settings: ModelSettings,
        instructions: String,
        prompt: String,
        context: List<ConversationMessage>,
        history: List<ModelHistory>,
        tools: List<ModelTool>,
        onText: (String) -> Unit
    ): ModelTurn {
        require(settings.presetId == null || ProviderCatalog.matches(settings) != null) {
            "预设服务商的地址或协议与当前配置不符。"
        }
        val endpoint = endpoint(settings)
        require(settings.apiKey.isNotBlank() && settings.model.isNotBlank()) { "请填写模型 ID 和 API Key。" }
        val request = Request.Builder().url(endpoint)
            .header("Accept", "text/event-stream")
            .post(requestBody(settings, endpoint, instructions, prompt, context, history, tools).toString()
                .toRequestBody("application/json".toMediaType()))
        when (settings.protocol) {
            ProviderProtocol.CHAT_COMPLETIONS, ProviderProtocol.RESPONSES ->
                request.header("Authorization", "Bearer ${settings.apiKey.trim()}")
            ProviderProtocol.ANTHROPIC -> request.header("x-api-key", settings.apiKey.trim())
                .header("anthropic-version", "2023-06-01")
        }
        return suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request.build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(IOException("模型连接失败或超时。"))
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use {
                            if (!it.isSuccessful) throw IOException("模型服务返回 HTTP ${it.code}。")
                            val body = it.body ?: throw IOException("模型响应为空。")
                            val source = body.source()
                            val isJson = body.contentType()?.subtype?.contains("json") == true
                            val parsed = if (isJson) {
                                val result = normalize(settings.protocol, readJson(source))
                                onText(result.text)
                                result
                            } else {
                                readStream(settings.protocol, source, onText)
                            }
                            if (continuation.isActive) continuation.resume(parsed)
                        }
                    } catch (e: Exception) {
                        if (continuation.isActive) {
                            val failure = if (e is IOException && e.message?.startsWith("模型") == true) e
                            else IOException("模型响应未完整返回或格式无效。")
                            continuation.resumeWithException(failure)
                        }
                    }
                }
            })
        }
    }

    private fun endpoint(settings: ModelSettings): HttpUrl {
        val url = settings.baseUrl.trim().toHttpUrlOrNull()
            ?: throw IllegalArgumentException("请输入有效的 HTTPS 模型 API 地址。")
        require(url.isHttps && url.username.isEmpty() && url.password.isEmpty()
            && url.query == null && url.fragment == null) { "模型 API 地址须为 HTTPS，且不含凭据、参数或片段。" }
        val suffix = when (settings.protocol) {
            ProviderProtocol.CHAT_COMPLETIONS -> listOf("chat", "completions")
            ProviderProtocol.RESPONSES -> listOf("responses")
            ProviderProtocol.ANTHROPIC -> listOf("messages")
        }
        val segments = url.pathSegments.dropLastWhile(String::isEmpty)
        val builder = url.newBuilder()
        if (url.pathSegments.last().isEmpty()) builder.removePathSegment(url.pathSegments.lastIndex)
        if (segments.takeLast(suffix.size) == suffix) return builder.build()
        if (segments.isEmpty() && url.host in setOf("api.openai.com", "api.anthropic.com")) {
            builder.addPathSegment("v1")
        }
        suffix.forEach(builder::addPathSegment)
        return builder.build()
    }

    private fun requestBody(
        settings: ModelSettings,
        endpoint: HttpUrl,
        instructions: String,
        prompt: String,
        context: List<ConversationMessage>,
        history: List<ModelHistory>,
        tools: List<ModelTool>
    ): JSONObject {
        val body = JSONObject().put("model", settings.model.trim()).put("stream", true)
        val messages = JSONArray()
        when (settings.protocol) {
            ProviderProtocol.CHAT_COMPLETIONS -> {
                messages.put(message("system", instructions))
                context.forEach { messages.put(message(it.role, it.text)) }
                messages.put(message("user", prompt))
                history.forEach { (turn, outputs) ->
                    messages.put(turn.native.getJSONObject(0))
                    turn.calls.zip(outputs).forEach { (call, output) ->
                        messages.put(message("tool", output).put("tool_call_id", call.id))
                    }
                }
                body.put("messages", messages)
                if (ProviderCatalog.requestsChatUsage(settings)) {
                    body.put("stream_options", JSONObject().put("include_usage", true))
                }
                if (tools.isNotEmpty()) body.put("tools", JSONArray(tools.map { tool ->
                    JSONObject().put("type", "function").put("function", definition(tool))
                }))
            }
            ProviderProtocol.RESPONSES -> {
                messages.put(message("developer", instructions))
                context.forEach { messages.put(message(it.role, it.text)) }
                messages.put(message("user", prompt))
                history.forEach { (turn, outputs) ->
                    for (i in 0 until turn.native.length()) messages.put(turn.native.getJSONObject(i))
                    turn.calls.zip(outputs).forEach { (call, output) ->
                        messages.put(JSONObject().put("type", "function_call_output")
                            .put("call_id", call.id).put("output", output))
                    }
                }
                body.put("input", messages).put("store", false)
                if (endpoint.host == "api.openai.com") {
                    body.put("include", JSONArray(listOf("reasoning.encrypted_content")))
                }
                if (tools.isNotEmpty()) body.put("tools", JSONArray(tools.map { tool ->
                    definition(tool).put("type", "function").put("strict", false)
                }))
            }
            ProviderProtocol.ANTHROPIC -> {
                context.dropWhile { it.role != "user" }.forEach { messages.put(message(it.role, it.text)) }
                messages.put(message("user", prompt))
                history.forEach { (turn, outputs) ->
                    messages.put(message("assistant", turn.native))
                    if (turn.calls.isNotEmpty()) messages.put(message("user", JSONArray(
                        turn.calls.zip(outputs).map { (call, output) ->
                            JSONObject().put("type", "tool_result").put("tool_use_id", call.id)
                                .put("content", output)
                        }
                    )))
                }
                body.put("system", instructions).put("messages", messages).put("max_tokens", 8192)
                if (tools.isNotEmpty()) body.put("tools", JSONArray(tools.map { tool ->
                    JSONObject().put("name", tool.name).put("description", tool.description)
                        .put("input_schema", tool.schema)
                }))
            }
        }
        ProviderCatalog.applyThinking(settings, body)
        return body
    }

    private fun definition(tool: ModelTool): JSONObject = JSONObject().put("name", tool.name)
        .put("description", tool.description).put("parameters", tool.schema)

    private fun message(role: String, content: Any) = JSONObject().put("role", role).put("content", content)

    private fun readJson(source: BufferedSource): JSONObject {
        if (source.request(MAX_RESPONSE_BYTES + 1)) throw IOException("模型响应超出大小限制。")
        return JSONObject(source.readUtf8())
    }

    private fun readStream(protocol: ProviderProtocol, source: BufferedSource, onText: (String) -> Unit): ModelTurn {
        val reader = when (protocol) {
            ProviderProtocol.CHAT_COMPLETIONS -> ChatStream(onText)
            ProviderProtocol.RESPONSES -> ResponsesStream(onText)
            ProviderProtocol.ANTHROPIC -> AnthropicStream(onText)
        }
        var bytes = 0L
        val event = StringBuilder()
        fun dispatch(): Boolean {
            if (event.isEmpty()) return false
            val data = event.toString()
            event.clear()
            if (data == "[DONE]") return true
            return reader.accept(JSONObject(data))
        }
        while (!source.exhausted()) {
            val end = source.indexOf(NEWLINE, 0, MAX_RESPONSE_BYTES - bytes + 1)
            val line = if (end >= 0) source.readUtf8LineStrict(end) else {
                if (source.request(MAX_RESPONSE_BYTES - bytes + 1)) {
                    throw IOException("模型流式响应超出大小限制。")
                }
                source.readUtf8()
            }
            bytes += if (end >= 0) end + 1 else line.toByteArray(Charsets.UTF_8).size.toLong()
            if (bytes > MAX_RESPONSE_BYTES) throw IOException("模型流式响应超出大小限制。")
            if (line.isEmpty()) {
                if (dispatch()) return reader.finish()
            } else if (line.startsWith("data:")) {
                if (event.isNotEmpty()) event.append('\n')
                event.append(line.removePrefix("data:").removePrefix(" "))
            }
        }
        dispatch()
        return reader.finish()
    }

    private interface StreamReader {
        fun accept(event: JSONObject): Boolean
        fun finish(): ModelTurn
    }

    private class ChatStream(private val onText: (String) -> Unit) : StreamReader {
        private class CallBuffer {
            var id = ""
            val name = StringBuilder()
            val args = StringBuilder()
            var extraContent: JSONObject? = null
        }

        private val text = StringBuilder()
        private val reasoning = StringBuilder()
        private val encryptedContent = StringBuilder()
        private val reasoningDetails = JSONArray()
        private var extraContent: JSONObject? = null
        private val refusal = StringBuilder()
        private val calls = sortedMapOf<Int, CallBuffer>()
        private var usage: ModelUsage? = null
        private var finish = ""

        override fun accept(event: JSONObject): Boolean {
            requireNoError(event)
            chatUsage(event.optJSONObject("usage"))?.let { usage = it }
            val choice = event.optJSONArray("choices")?.optJSONObject(0) ?: return false
            val delta = choice.optJSONObject("delta")
            val part = delta?.string("content").orEmpty()
            if (part.isNotEmpty()) {
                text.append(part)
                onText(text.toString())
            }
            reasoning.append(delta?.string("reasoning_content")?.ifEmpty { delta.string("reasoning") }.orEmpty())
            encryptedContent.append(delta?.string("encrypted_content").orEmpty())
            delta?.optJSONObject("extra_content")?.let { extraContent = it }
            delta?.optJSONArray("reasoning_details")?.objects()?.forEach { reasoningDetails.put(it) }
            refusal.append(delta?.string("refusal").orEmpty())
            delta?.optJSONArray("tool_calls")?.objects()?.forEach { item ->
                val index = item.optInt("index", -1)
                require(index in 0 until MAX_CALLS)
                val call = calls.getOrPut(index, ::CallBuffer)
                val id = item.string("id")
                if (id.isNotBlank()) call.id = id
                item.optJSONObject("extra_content")?.let { call.extraContent = it }
                item.optJSONObject("function")?.let {
                    call.name.append(it.string("name"))
                    call.args.append(it.string("arguments"))
                }
            }
            val reason = choice.string("finish_reason")
            if (reason.isNotEmpty()) finish = reason
            return false
        }

        override fun finish(): ModelTurn {
            val content = if (text.isNotEmpty()) text.toString() else refusal.toString()
            val message = JSONObject().put("role", "assistant")
                .put("content", if (content.isEmpty()) JSONObject.NULL else content)
            if (reasoning.isNotEmpty()) message.put("reasoning_content", reasoning.toString())
            if (encryptedContent.isNotEmpty()) message.put("encrypted_content", encryptedContent.toString())
            if (reasoningDetails.length() != 0) message.put("reasoning_details", reasoningDetails)
            extraContent?.let { message.put("extra_content", it) }
            if (calls.isNotEmpty()) message.put("tool_calls", JSONArray(calls.values.map { call ->
                JSONObject().put("id", call.id).put("type", "function").put("function",
                    JSONObject().put("name", call.name.toString()).put("arguments", call.args.toString()))
                    .apply { call.extraContent?.let { put("extra_content", it) } }
            }))
            return normalizeChat(JSONObject().put("finish_reason", finish).put("message", message), usage)
        }
    }

    private class ResponsesStream(private val onText: (String) -> Unit) : StreamReader {
        private var output: JSONObject? = null
        private val text = StringBuilder()

        override fun accept(event: JSONObject): Boolean {
            requireNoError(event)
            return when (event.string("type")) {
                "response.output_text.delta", "response.refusal.delta" -> {
                    text.append(event.string("delta"))
                    onText(text.toString())
                    false
                }
                "response.completed" -> {
                    output = event.getJSONObject("response")
                    true
                }
                "response.failed", "response.incomplete", "error" ->
                    throw IOException("模型未完整返回，已保留任务进度。")
                else -> false
            }
        }

        override fun finish(): ModelTurn = normalizeResponses(
            output ?: throw IOException("模型响应在完成前中断。")
        )
    }

    private class AnthropicStream(private val onText: (String) -> Unit) : StreamReader {
        private data class Block(val content: JSONObject, val arguments: StringBuilder = StringBuilder())

        private val blocks = sortedMapOf<Int, Block>()
        private val completed = mutableSetOf<Int>()
        private val text = StringBuilder()
        private val usage = JSONObject()
        private var reason = ""
        private var stopped = false

        override fun accept(event: JSONObject): Boolean {
            requireNoError(event)
            val index = event.optInt("index", -1)
            when (event.string("type")) {
                "message_start" -> captureUsage(event.optJSONObject("message")?.optJSONObject("usage"))
                "content_block_start" -> {
                    require(index in 0 until 100 && index !in blocks)
                    val content = event.getJSONObject("content_block")
                    blocks[index] = Block(content)
                    if (content.string("type") == "text") {
                        text.append(content.string("text"))
                        onText(text.toString())
                    }
                }
                "content_block_delta" -> {
                    require(index !in completed)
                    val block = checkNotNull(blocks[index])
                    val delta = event.getJSONObject("delta")
                    when (delta.string("type")) {
                        "text_delta" -> {
                            val part = delta.string("text")
                            block.content.put("text", block.content.string("text") + part)
                            text.append(part)
                            onText(text.toString())
                        }
                        "input_json_delta" -> block.arguments.append(delta.string("partial_json"))
                        "thinking_delta" -> block.content.put("thinking",
                            block.content.string("thinking") + delta.string("thinking"))
                        "signature_delta" -> block.content.put("signature",
                            block.content.string("signature") + delta.string("signature"))
                    }
                }
                "content_block_stop" -> {
                    val block = checkNotNull(blocks[index])
                    if (block.arguments.isNotEmpty()) {
                        block.content.put("input", JSONObject(block.arguments.toString()))
                    }
                    require(completed.add(index))
                }
                "message_delta" -> {
                    val updatedReason = event.getJSONObject("delta").string("stop_reason")
                    if (updatedReason.isNotEmpty()) reason = updatedReason
                    captureUsage(event.optJSONObject("usage"))
                }
                "message_stop" -> stopped = true
            }
            return stopped
        }

        private fun captureUsage(snapshot: JSONObject?) {
            if (snapshot == null) return
            for (name in ANTHROPIC_USAGE_FIELDS) {
                snapshot.tokenCount(name)?.let { usage.put(name, it) }
            }
        }

        override fun finish(): ModelTurn {
            if (!stopped) throw IOException("模型响应在完成前中断。")
            if (blocks.keys != completed) throw IOException("模型未返回完整工具参数。")
            return normalizeAnthropic(JSONObject().put("stop_reason", reason).put("usage", usage)
                .put("content", JSONArray(blocks.values.map(Block::content))))
        }
    }

    private companion object {
        const val MAX_RESPONSE_BYTES = 4_000_000L
        const val MAX_CALLS = 16
        const val NEWLINE: Byte = 10
        val ANTHROPIC_USAGE_FIELDS = listOf("input_tokens", "output_tokens", "cache_creation_input_tokens", "cache_read_input_tokens")

        fun normalize(protocol: ProviderProtocol, response: JSONObject): ModelTurn {
            requireNoError(response)
            return when (protocol) {
                ProviderProtocol.CHAT_COMPLETIONS -> normalizeChat(response.getJSONArray("choices").getJSONObject(0),
                    chatUsage(response.optJSONObject("usage")))
                ProviderProtocol.RESPONSES -> normalizeResponses(response)
                ProviderProtocol.ANTHROPIC -> normalizeAnthropic(response)
            }
        }

        fun normalizeChat(choice: JSONObject, usage: ModelUsage?): ModelTurn {
            val message = choice.getJSONObject("message")
            val calls = message.optJSONArray("tool_calls")?.objects().orEmpty().map { item ->
                val function = item.getJSONObject("function")
                ModelCall(item.string("id"), function.string("name"), function.string("arguments"))
            }
            val reason = choice.string("finish_reason")
            requireComplete(reason, setOf("stop", "normal", "tool_calls"))
            if (reason == "tool_calls" && calls.isEmpty()) throw IOException("模型未返回完整工具参数。")
            return turn(message.string("content").ifEmpty { message.string("refusal") }, calls,
                JSONArray().put(message), usage)
        }

        fun normalizeResponses(response: JSONObject): ModelTurn {
            requireComplete(response.string("status"), setOf("completed"))
            val output = response.getJSONArray("output").objects()
            val messages = output.filter { it.string("type") == "message" }
            val text = messages.flatMap { it.getJSONArray("content").objects() }.joinToString("\n") {
                it.string("text").ifEmpty { it.string("refusal") }
            }
            val calls = output.filter { it.string("type") == "function_call" }.map { item ->
                requireComplete(item.string("status").ifEmpty { "completed" }, setOf("completed"))
                ModelCall(item.string("call_id"), item.string("name"), item.string("arguments"))
            }
            val replay = output.filter { item ->
                item.string("type") in setOf("message", "function_call") ||
                    item.string("type") == "reasoning" && item.string("encrypted_content").isNotEmpty()
            }
            val usage = response.optJSONObject("usage")
            return turn(text, calls, JSONArray(replay), usage?.let {
                modelUsage(it.tokenCount("input_tokens"), it.tokenCount("output_tokens"), it.tokenCount("total_tokens"))
            })
        }

        fun normalizeAnthropic(response: JSONObject): ModelTurn {
            requireComplete(response.string("stop_reason"), setOf("end_turn", "tool_use", "stop_sequence", "refusal"))
            val blocks = response.getJSONArray("content").objects()
            val calls = blocks.filter { it.string("type") == "tool_use" }.map {
                ModelCall(it.string("id"), it.string("name"), it.getJSONObject("input").toString())
            }
            if (response.string("stop_reason") == "tool_use" && calls.isEmpty()) {
                throw IOException("模型未返回完整工具参数。")
            }
            return turn(blocks.filter { it.string("type") == "text" }.joinToString("\n") { it.string("text") },
                calls, JSONArray(blocks), anthropicUsage(response.optJSONObject("usage")))
        }

        fun turn(text: String, calls: List<ModelCall>, native: JSONArray, usage: ModelUsage?): ModelTurn {
            require(calls.size <= MAX_CALLS && calls.map(ModelCall::id).toSet().size == calls.size)
            require(calls.all { it.id.isNotBlank() && it.id.length <= 256 && it.name.isNotBlank() })
            if (text.isBlank() && calls.isEmpty()) throw IOException("模型没有返回内容。")
            return ModelTurn(text, calls, native, usage)
        }

        fun chatUsage(usage: JSONObject?): ModelUsage? = usage?.let {
            modelUsage(it.tokenCount("prompt_tokens"), it.tokenCount("completion_tokens"), it.tokenCount("total_tokens"))
        }

        fun anthropicUsage(usage: JSONObject?): ModelUsage? {
            val input = usage?.tokenCount("input_tokens") ?: return null
            val cacheCreation = usage.tokenCount("cache_creation_input_tokens") ?: 0
            val cacheRead = usage.tokenCount("cache_read_input_tokens") ?: 0
            val totalInput = safeSum(safeSum(input, cacheCreation) ?: return null, cacheRead) ?: return null
            return modelUsage(totalInput, usage.tokenCount("output_tokens"), null)
        }

        fun modelUsage(input: Long?, output: Long?, total: Long?): ModelUsage? {
            val count = total ?: safeSum(input ?: return null, output ?: return null) ?: return null
            return ModelUsage(input, output, count)
        }

        fun safeSum(left: Long, right: Long): Long? = if (left <= Long.MAX_VALUE - right) left + right else null

        fun requireNoError(event: JSONObject) {
            if (!event.isNull("error") || event.string("type") == "error") {
                throw IOException("模型服务报告请求失败。")
            }
        }

        fun requireComplete(status: String, allowed: Set<String>) {
            if (status !in allowed) throw IOException("模型响应未完成，已保留任务进度。")
        }
    }
}

private fun JSONObject.string(key: String): String = opt(key) as? String ?: ""

private fun JSONObject.tokenCount(key: String): Long? =
    (opt(key) as? Number)?.toString()?.toLongOrNull()?.takeIf { it >= 0 }

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
