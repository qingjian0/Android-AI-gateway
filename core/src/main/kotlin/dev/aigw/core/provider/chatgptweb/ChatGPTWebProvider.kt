package dev.aigw.core.provider.chatgptweb

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonNull
import com.google.gson.JsonParser
import dev.aigw.core.provider.AggregatedChatCall
import dev.aigw.core.provider.AuthKind
import dev.aigw.core.provider.ChatCall
import dev.aigw.core.provider.ErrorKind
import dev.aigw.core.provider.FailedChatCall
import dev.aigw.core.provider.LineTransformStream
import dev.aigw.core.provider.OpenAiSseAggregator
import dev.aigw.core.provider.Provider
import dev.aigw.core.provider.ProviderAccount
import dev.aigw.core.provider.ProviderModel
import dev.aigw.core.provider.ProviderModelCatalogView
import dev.aigw.core.provider.StreamingChatCall
import dev.aigw.core.provider.UpstreamError
import dev.aigw.core.provider.isStreamingBody
import dev.aigw.core.provider.requestedModelOf
import dev.aigw.core.util.HttpSupport
import dev.aigw.core.util.arrayOrNull
import dev.aigw.core.util.asObjectOrNull
import dev.aigw.core.util.objOrNull
import dev.aigw.core.util.stringOrNull
import java.util.UUID

/**
 * ChatGPT 网页普通对话通道。与 Codex Responses Provider 分开存储、单独路由。
 *
 * 使用用户自己 ChatGPT 网页会话 Cookie 换取网页 session accessToken；
 * 不执行登录绕过，也不处理 Sentinel/Turnstile 挑战。上游要求额外验证时原样返回错误。
 */
class ChatGPTWebProvider : Provider {
    override val id = ID
    override val displayName = "ChatGPT 网页版"
    override val authKind = AuthKind.NONE

    override fun importCredentials(raw: String): ProviderAccount? {
        val input = raw.trim()
        if (input.isEmpty()) return null
        val cookie = runCatching {
            val obj = JsonParser.parseString(input).asJsonObject
            obj.stringOrNull("cookie")
                ?: obj.stringOrNull("session_token")?.let { "$SESSION_COOKIE=$it" }
                ?: obj.stringOrNull("sessionToken")?.let { "$SESSION_COOKIE=$it" }
        }.getOrNull() ?: input
        if (cookie.isBlank()) return null
        val cookieValue = cookie.removePrefix("Cookie:").trim()
        val normalized = if (cookieValue.contains("=")) cookieValue else "$SESSION_COOKIE=$cookieValue"
        val uid = "web-" + UUID.nameUUIDFromBytes(normalized.toByteArray()).toString().take(12)
        return ProviderAccount(id, uid, "ChatGPT 网页会话", JsonObject().apply {
            addProperty("cookie", normalized)
        }.toString())
    }

    override fun listModels(account: ProviderAccount?): ProviderModelCatalogView {
        if (account == null) return ProviderModelCatalogView(emptyList(), false, "")
        return ProviderModelCatalogView(
            listOf(ProviderModel("auto", "Auto")),
            false,
            "",
        )
    }

    override fun resolveModel(requested: String): String {
        val model = requested.trim().removePrefix("$id/").removePrefix("models/")
        return if (model.isEmpty() || model.equals("auto", ignoreCase = true)) "gpt-5.1" else model
    }

    override fun openChat(account: ProviderAccount, openAiBody: String): ChatCall {
        val cookie = runCatching {
            JsonParser.parseString(account.secret).asJsonObject.stringOrNull("cookie")
        }.getOrNull().orEmpty()
        if (cookie.isBlank()) return FailedChatCall(401, error("ChatGPT 网页 Cookie 为空，请重新导入会话 Cookie"))

        val session = request(
            "$BASE/api/auth/session", "GET",
            mapOf("Cookie" to cookie, "Accept" to "application/json"),
        )
        if (session.first !in 200..299) return FailedChatCall(401, error("ChatGPT 网页会话无效（HTTP ${session.first}），请重新导入 Cookie"))
        val accessToken = runCatching {
            JsonParser.parseString(session.second).asJsonObject.stringOrNull("accessToken")
        }.getOrNull().orEmpty()
        if (accessToken.isBlank()) return FailedChatCall(401, error("网页会话没有 accessToken；请确认导入的是有效的 ChatGPT 登录 Cookie"))

        val source = runCatching { JsonParser.parseString(openAiBody).asJsonObject }.getOrNull()
            ?: return FailedChatCall(400, error("请求 JSON 无效"))
        val messages = source.arrayOrNull("messages") ?: return FailedChatCall(400, error("缺少 messages"))
        val prompt = messages.mapNotNull { it.asObjectOrNull() }.joinToString("\n\n") { msg ->
            val role = msg.stringOrNull("role") ?: "user"
            val content = when (val value = msg.get("content")) {
                null -> ""
                else -> if (value.isJsonPrimitive) value.asString else value.toString()
            }
            "$role: $content"
        }.trim()
        if (prompt.isEmpty()) return FailedChatCall(400, error("消息内容为空"))

        val model = resolveModel(requestedModelOf(openAiBody))
        val body = JsonObject().apply {
            addProperty("action", "next")
            add("messages", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("id", UUID.randomUUID().toString())
                    add("author", JsonObject().apply { addProperty("role", "user") })
                    add("content", JsonObject().apply {
                        addProperty("content_type", "text")
                        add("parts", JsonArray().apply { add(prompt) })
                    })
                    add("metadata", JsonObject().apply { addProperty("message_source", "conversation") })
                })
            })
            addProperty("parent_message_id", "client-created-root")
            addProperty("model", model)
            addProperty("conversation_id", null as String?)
            addProperty("timezone_offset_min", -java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000)
            addProperty("history_and_training_disabled", true)
            addProperty("client_prepare_state", "success")
        }

        val conn = try {
            HttpSupport.open(
                url = "$BASE/backend-api/f/conversation",
                method = "POST",
                headers = mapOf(
                    "Authorization" to "Bearer $accessToken",
                    "Cookie" to cookie,
                    "Content-Type" to "application/json",
                    "Accept" to "text/event-stream",
                    "Origin" to BASE,
                    "Referer" to "$BASE/",
                    "User-Agent" to USER_AGENT,
                ),
                body = body.toString(),
                connectTimeoutMs = TIMEOUT,
                readTimeoutMs = READ_TIMEOUT,
            )
        } catch (e: Exception) {
            return FailedChatCall(502, error("连接 ChatGPT 失败：${e.message}"))
        }
        val status = runCatching { conn.responseCode }.getOrDefault(502)
        if (status !in 200..299) {
            val raw = HttpSupport.readBody(conn)
            conn.disconnect()
            return FailedChatCall(status, error(explain(status, raw)))
        }
        val upstream = try { conn.inputStream } catch (e: Exception) {
            conn.disconnect()
            return FailedChatCall(502, error("读取 ChatGPT 响应失败：${e.message}"))
        }
        var emittedText = ""
        val translated = LineTransformStream(
            upstream,
            transform = { line ->
                val (fullText, chunks) = translateEvent(line, model)
                val delta = when {
                    fullText.startsWith(emittedText) -> fullText.substring(emittedText.length)
                    fullText != emittedText -> fullText
                    else -> ""
                }
                if (fullText.isNotEmpty()) emittedText = fullText
                if (delta.isEmpty()) emptyList() else chunks(delta)
            },
            onFinish = { listOf("data: [DONE]\n\n") },
        )
        return if (isStreamingBody(openAiBody)) {
            StreamingChatCall(200, translated) { conn.disconnect() }
        } else {
            val completion = OpenAiSseAggregator.aggregate(translated, model)
            conn.disconnect()
            if (OpenAiSseAggregator.isEmptyCompletion(completion)) {
                FailedChatCall(502, error("ChatGPT 返回了空回复"))
            } else AggregatedChatCall(200, completion)
        }
    }

    private fun translateEvent(line: String, model: String): Pair<String, (String) -> List<String>> {
        if (!line.startsWith("data:")) return "" to { emptyList() }
        val raw = line.removePrefix("data:").trim()
        if (raw.isEmpty() || raw == "[DONE]") return "" to { emptyList() }
        val root = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()
            ?: return "" to { emptyList() }
        val message = root.objOrNull("message") ?: root
        val content = message.objOrNull("content")
        val fullText = content?.arrayOrNull("parts")?.mapNotNull {
            if (it.isJsonPrimitive) it.asString else null
        }?.joinToString("").orEmpty()
        return fullText to { delta ->
            if (delta.isEmpty()) emptyList() else {
                val chunk = JsonObject().apply {
                    addProperty("id", "chatcmpl-${message.stringOrNull("id") ?: "web"}")
                    addProperty("object", "chat.completion.chunk")
                    addProperty("created", System.currentTimeMillis() / 1000)
                    addProperty("model", model)
                    add("choices", JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty("index", 0)
                            add("delta", JsonObject().apply { addProperty("content", delta) })
                            add("finish_reason", JsonNull.INSTANCE)
                        })
                    })
                }
                listOf("data: $chunk\n\n")
            }
        }
    }

    override fun classify(status: Int, body: String): UpstreamError {
        val message = runCatching {
            JsonParser.parseString(body).asJsonObject.objOrNull("error")?.stringOrNull("message")
        }.getOrNull() ?: body.take(240).ifBlank { "ChatGPT 网页请求失败（HTTP $status）" }
        val kind = when (status) {
            401 -> ErrorKind.SESSION_DEAD
            // 403 may be a Sentinel/Turnstile challenge, not a revoked login.
            403 -> ErrorKind.CLIENT
            404 -> ErrorKind.NOT_FOUND
            429 -> ErrorKind.SOFT_RATE
            in 500..599 -> ErrorKind.SERVER
            else -> ErrorKind.CLIENT
        }
        return UpstreamError(kind, message)
    }

    override fun hosts(): List<String> = listOf("chatgpt.com", "openai.com")

    private fun request(url: String, method: String, headers: Map<String, String>): Pair<Int, String> {
        val conn = HttpSupport.open(url, method, headers, connectTimeoutMs = TIMEOUT, readTimeoutMs = TIMEOUT)
        return try { conn.responseCode to HttpSupport.readBody(conn) } finally { conn.disconnect() }
    }

    private fun explain(status: Int, raw: String): String = when (status) {
        401 -> "ChatGPT 网页认证失败，请重新导入有效 Cookie"
        403 -> "ChatGPT 拒绝了网页请求（可能需要 Sentinel/浏览器验证）；本模块不会绕过验证。原始响应：${raw.take(180)}"
        429 -> "ChatGPT 网页请求频率受限，请稍后再试"
        else -> "ChatGPT 网页接口返回 HTTP $status：${raw.take(220)}"
    }

    private fun error(message: String) = JsonObject().apply {
        add("error", JsonObject().apply {
            addProperty("message", message)
            addProperty("type", "upstream_error")
        })
    }.toString()

    companion object {
        const val ID = "chatgpt-web"
        private const val BASE = "https://chatgpt.com"
        private const val SESSION_COOKIE = "__Secure-next-auth.session-token"
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 17) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36"
        private const val TIMEOUT = 15_000
        private const val READ_TIMEOUT = 180_000
    }
}
