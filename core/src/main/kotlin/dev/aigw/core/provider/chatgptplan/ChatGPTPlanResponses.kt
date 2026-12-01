package dev.aigw.core.provider.chatgptplan

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.aigw.core.provider.ProviderModel
import dev.aigw.core.util.objOrNull
import dev.aigw.core.util.stringOrNull

/** OpenAI Chat Completions ⇄ SIWC Plan Usage Responses API adapter. */
object ChatGPTPlanResponses {
    fun toResponsesRequest(openAiBody: String, model: String): String {
        val body = runCatching { JsonParser.parseString(openAiBody).asJsonObject }.getOrNull()
            ?: throw IllegalArgumentException("请求体不是合法 JSON")
        val messages = body.get("messages")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: throw IllegalArgumentException("请求缺少 messages 数组")
        val input = JsonArray()
        val instructions = mutableListOf<String>()
        for (element in messages) {
            if (!element.isJsonObject) continue
            val message = element.asJsonObject
            val role = message.stringOrNull("role").orEmpty().lowercase()
            val content = textContent(message.get("content"))
            when (role) {
                "system", "developer" -> if (content.isNotBlank()) instructions += content
                "user", "assistant" -> {
                    require(message.get("tool_calls") == null) { "当前 Plan Usage Preview 暂不支持函数工具调用" }
                    input.add(JsonObject().apply {
                        addProperty("role", role)
                        addProperty("content", content)
                    })
                }
                "tool", "function" -> throw IllegalArgumentException("当前 Plan Usage Preview 暂不支持工具结果消息")
            }
        }
        require(input.size() > 0) { "请求没有可发送的 user/assistant 消息" }
        val tools = body.get("tools")?.takeIf { it.isJsonArray }?.asJsonArray
        require(tools == null || tools.size() == 0) {
            "当前 Plan Usage Preview 暂不支持工具定义"
        }
        return JsonObject().apply {
            addProperty("model", model)
            add("input", input)
            addProperty("stream", true)
            addProperty("store", false)
            if (instructions.isNotEmpty()) addProperty("instructions", instructions.joinToString("\n\n"))
        }.toString()
    }

    private fun textContent(element: com.google.gson.JsonElement?): String {
        if (element == null || element.isJsonNull) return ""
        if (element.isJsonPrimitive) return element.asString
        if (!element.isJsonArray) throw IllegalArgumentException("当前 Plan Usage Preview 仅支持文本消息")
        val result = StringBuilder()
        for (part in element.asJsonArray) {
            if (!part.isJsonObject) continue
            val obj = part.asJsonObject
            val type = obj.stringOrNull("type")
            require(type == "text" || type == "input_text" || type == "output_text") {
                "当前 Plan Usage Preview 暂不支持图片、音频或视频输入"
            }
            obj.stringOrNull("text")?.let { result.append(it) }
        }
        return result.toString()
    }

    /** Only explicitly list-visible models are exposed; no synthetic model names are added. */
    fun parseModels(raw: String): List<ProviderModel> {
        val root = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return emptyList()
        val items = root.get("models")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: root.get("data")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: return emptyList()
        return items.mapNotNull { element ->
            if (!element.isJsonObject) return@mapNotNull null
            val item = element.asJsonObject
            if (!item.stringOrNull("visibility").equals("list", ignoreCase = true)) return@mapNotNull null
            val id = item.stringOrNull("slug")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val name = item.stringOrNull("display_name")?.takeIf { it.isNotBlank() } ?: id
            val context = item.get("context_window")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L
            ProviderModel(id = id, name = name, contextWindow = context)
        }
    }

    class SseTranslator(private val model: String) {
        private val completionId = "chatcmpl-plan-" + System.nanoTime()
        private val created = System.currentTimeMillis() / 1000L
        private var finished = false
        var completed: Boolean = false
            private set

        fun translate(line: String): List<String> {
            if (!line.startsWith("data:")) return emptyList()
            val payload = line.removePrefix("data:").trim()
            if (payload.isEmpty() || payload == "[DONE]") return emptyList()
            val event = runCatching { JsonParser.parseString(payload).asJsonObject }.getOrNull() ?: return emptyList()
            return when (event.stringOrNull("type")) {
                "response.created" -> listOf(chunk(JsonObject().apply { addProperty("role", "assistant") }))
                "response.output_text.delta" -> {
                    val delta = event.stringOrNull("delta").orEmpty()
                    if (delta.isEmpty()) emptyList() else listOf(chunk(JsonObject().apply { addProperty("content", delta) }))
                }
                "response.completed" -> {
                    if (finished) emptyList() else {
                        finished = true
                        completed = true
                        listOf(finishChunk("stop"), DONE)
                    }
                }
                "response.incomplete" -> fail(
                    event.objOrNull("response")?.objOrNull("incomplete_details")?.stringOrNull("reason")
                        ?: "response.incomplete",
                )
                "response.failed", "error" -> fail(
                    event.objOrNull("response")?.objOrNull("error")?.stringOrNull("message")
                        ?: event.objOrNull("error")?.stringOrNull("message")
                        ?: event.stringOrNull("message")
                        ?: "Responses API request failed",
                )
                else -> emptyList()
            }
        }

        fun onFinish(): List<String> {
            if (finished) return emptyList()
            return fail("流结束时未收到 response.completed")
        }

        private fun fail(message: String): List<String> {
            if (finished) return emptyList()
            finished = true
            return listOf(
                chunk(JsonObject().apply { addProperty("content", "[ChatGPT Plan 错误] ${message.take(400)}") }),
                finishChunk("stop"),
                DONE,
            )
        }

        private fun finishChunk(reason: String): String {
            val choice = JsonObject().apply {
                addProperty("index", 0)
                add("delta", JsonObject())
                addProperty("finish_reason", reason)
            }
            return frame(JsonObject().apply { add("choices", JsonArray().apply { add(choice) }) })
        }

        private fun chunk(delta: JsonObject): String {
            val choice = JsonObject().apply {
                addProperty("index", 0)
                add("delta", delta)
                add("finish_reason", com.google.gson.JsonNull.INSTANCE)
            }
            return frame(JsonObject().apply { add("choices", JsonArray().apply { add(choice) }) })
        }

        private fun frame(payload: JsonObject): String {
            payload.addProperty("id", completionId)
            payload.addProperty("object", "chat.completion.chunk")
            payload.addProperty("created", created)
            payload.addProperty("model", model)
            return "data: $payload\n\n"
        }

        private companion object { const val DONE = "data: [DONE]\n\n" }
    }
}
