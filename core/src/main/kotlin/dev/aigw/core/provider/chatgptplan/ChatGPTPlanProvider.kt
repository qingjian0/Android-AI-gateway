package dev.aigw.core.provider.chatgptplan

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.aigw.core.provider.AccountAwareLoopbackOAuthSupport
import dev.aigw.core.provider.AggregatedChatCall
import dev.aigw.core.provider.AuthKind
import dev.aigw.core.provider.ChatCall
import dev.aigw.core.provider.CreditInfo
import dev.aigw.core.provider.ErrorKind
import dev.aigw.core.provider.FailedChatCall
import dev.aigw.core.provider.LineTransformStream
import dev.aigw.core.provider.LoopbackOAuthSupport
import dev.aigw.core.provider.OpenAiSseAggregator
import dev.aigw.core.provider.Provider
import dev.aigw.core.provider.ProviderAccount
import dev.aigw.core.provider.ProviderAccountRevocation
import dev.aigw.core.provider.ProviderHooks
import dev.aigw.core.provider.ProviderModel
import dev.aigw.core.provider.ProviderModelCatalogView
import dev.aigw.core.provider.StreamingChatCall
import dev.aigw.core.provider.UpstreamError
import dev.aigw.core.provider.isStreamingBody
import dev.aigw.core.provider.requestedModelOf
import dev.aigw.core.store.KeyValueStore
import dev.aigw.core.util.HttpSupport
import dev.aigw.core.util.stringOrNull
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * Independent Sign in with ChatGPT Plan Usage provider.
 *
 * Only SIWC credentials minted for https://api.openai.com/v1 are accepted here.
 * ChatGPT Android App Session and Codex credentials are intentionally separate.
 */
class ChatGPTPlanProvider(
    private val store: KeyValueStore,
    private val hooks: ProviderHooks? = null,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : Provider, AccountAwareLoopbackOAuthSupport, ProviderAccountRevocation {

    override val id: String get() = ID
    override val displayName: String get() = DISPLAY_NAME
    override val authKind: AuthKind get() = AuthKind.OAUTH_LOOPBACK
    override val callbackPort: Int get() = CALLBACK_PORT
    override val callbackPath: String get() = ChatGPTPlanAuthClient.CALLBACK_PATH

    private val authClient = ChatGPTPlanAuthClient()
    private val identityVerifier = ChatGPTPlanIdentityVerifier(
        nowSeconds = { nowMillis() / 1000L },
    )
    private val modelCache = AtomicReference<ModelCache?>(null)
    private val refreshLock = Any()
    private val lastRefreshed = ConcurrentHashMap<String, Long>()
    private val refreshCooldownUntil = ConcurrentHashMap<String, Long>()

    @Volatile
    private var pendingAttempt: PendingAttempt? = null

    private data class PendingAttempt(
        val attempt: ChatGPTPlanAuthClient.Attempt,
        val createdAtMillis: Long,
        val existingAccount: ProviderAccount?,
    )
    private data class ModelCache(val accountUid: String, val models: List<ProviderModel>, val at: Long)

    override fun buildAuthUrl(account: ProviderAccount?): String {
        val existingCredential = account?.let(::credentialOf)
        val attempt = authClient.newAttempt(
            CALLBACK_PORT,
            persistentHostId(),
            existingCredential?.issuedClientId,
        )
        pendingAttempt = PendingAttempt(attempt, nowMillis(), account)
        return authClient.buildAuthorizationUrl(
            attempt,
            APP_NAME,
            idTokenHint = existingCredential?.idToken,
            loginHint = existingCredential?.email,
        )
    }

    override fun completeCallback(callbackUrl: String): ProviderAccount {
        val pending = consumePendingAttempt()
        val attempt = pending.attempt
        val callback = URI(callbackUrl)
        require(
            callback.scheme == "http" &&
                callback.host == "127.0.0.1" &&
                callback.port == CALLBACK_PORT &&
                callback.path == callbackPath &&
                callback.userInfo == null &&
                callback.fragment == null
        ) { "SIWC loopback 回调地址与本次授权不匹配" }
        val issuedAndCode = authClient.validateCallback(attempt, authClient.parseCallback(callbackUrl))
        return completeCodeExchange(pending, issuedAndCode.first, issuedAndCode.second)
    }

    /** Required by the shared OAuth interface; SIWC first registration needs the full callback URL. */
    override fun exchangeCode(code: String): ProviderAccount {
        val pending = consumePendingAttempt()
        val attempt = pending.attempt
        val clientId = attempt.expectedClientId
            ?: throw IllegalStateException("SIWC 首次动态注册必须使用完整 loopback 回调，不能只传 code")
        return completeCodeExchange(pending, clientId, code)
    }

    private fun consumePendingAttempt(): PendingAttempt {
        val pending = pendingAttempt ?: throw IllegalStateException("SIWC 登录会话已失效，请重新发起登录")
        pendingAttempt = null
        require(nowMillis() - pending.createdAtMillis <= LOGIN_TTL_MS) {
            "SIWC 登录会话已超时，请重新发起登录"
        }
        return pending
    }

    private fun completeCodeExchange(
        pending: PendingAttempt,
        clientId: String,
        code: String,
    ): ProviderAccount {
        val attempt = pending.attempt
        // Persist each OpenAI-issued registration ID before exchange; each account keeps its own ID.
        store.write(ISSUED_CLIENT_PREFIX + digest(clientId), clientId)
        store.flush()

        val tokens = authClient.exchangeCode(
            clientId = clientId,
            code = code,
            verifier = attempt.pkce.verifier,
            redirectUri = attempt.redirectUri,
        )
        val identity = identityVerifier.verify(tokens.idToken, clientId, attempt.nonce)
        val existingAccount = pending.existingAccount
        if (existingAccount != null) {
            val previous = credentialOf(existingAccount)
            require(previous.issuedClientId == clientId && previous.subject == identity.subject) {
                "重新授权返回的 ChatGPT 身份或 client ID 与所选账号不匹配，原凭证未覆盖"
            }
        }
        store.write(ISSUED_CLIENT_PREFIX + digest(identity.subject + "|" + clientId), clientId)
        store.flush()
        val credential = ChatGPTPlanCredential.fromVerifiedIdentity(
            issuedClientId = clientId,
            identity = identity,
            tokenSet = tokens,
            nowMillis = nowMillis(),
        )
        if (!credential.canUsePlan) {
            hooks?.onLog?.invoke(
                "SIWC 身份验证成功，但 token response 未同时授予 resource.invoke 与 chatgpt.tokens.use.direct；账号已保存为不可推理状态",
            )
        }
        if (existingAccount != null && !credential.canUsePlan) {
            throw IllegalStateException("重新授权未保留 Plan Usage 权限，原账号凭证保持不变")
        }
        val nickname = buildString {
            append(identity.email.ifBlank { identity.name.ifBlank { "ChatGPT Plan Usage" } })
            if (!credential.canUsePlan) append(" · 无 Plan Usage 权限")
        }
        return ProviderAccount(
            providerId = id,
            uid = existingAccount?.uid ?: digest(identity.subject + "|" + clientId),
            nickname = existingAccount?.nickname ?: nickname,
            secret = credential.toJson(),
        )
    }

    override fun listModels(account: ProviderAccount?): ProviderModelCatalogView {
        if (account == null) return ProviderModelCatalogView(emptyList(), false, "")
        val credential = runCatching { credentialOf(account) }.getOrElse {
            return ProviderModelCatalogView(emptyList(), false, it.message ?: "SIWC 凭证无效")
        }
        if (!credential.canUsePlan) {
            return ProviderModelCatalogView(
                emptyList(),
                false,
                "此账号的 SIWC 授权没有 chatgpt.tokens.use.direct，无法使用 Plan Usage",
            )
        }
        val cached = modelCache.get()
        val now = nowMillis()
        if (cached != null && cached.accountUid == account.uid && now - cached.at < MODEL_CACHE_TTL_MS) {
            return ProviderModelCatalogView(cached.models, false, "")
        }
        return try {
            val models = fetchModels(credential)
            modelCache.set(ModelCache(account.uid, models, now))
            ProviderModelCatalogView(models, false, "")
        } catch (e: Exception) {
            if (cached != null && cached.accountUid == account.uid) ProviderModelCatalogView(cached.models, true, e.message.orEmpty())
            else ProviderModelCatalogView(emptyList(), false, e.message ?: "Plan Usage 模型列表拉取失败")
        }
    }

    override fun invalidateModelCache() {
        modelCache.set(null)
    }

    override fun resolveModel(requested: String): String {
        val model = requested.trim().removePrefix("models/").trim()
        if (model.isEmpty() || model.equals("auto", ignoreCase = true)) {
            return ""
        }
        return modelCache.get()?.models?.firstOrNull { it.id.equals(model, ignoreCase = true) }?.id ?: model
    }

    private fun fetchModels(credential: ChatGPTPlanCredential): List<ProviderModel> {
        val connection = HttpSupport.open(
            url = "$API_BASE/models",
            method = "GET",
            headers = apiHeaders(credential),
            connectTimeoutMs = CONNECT_TIMEOUT_MS,
            readTimeoutMs = CONNECT_TIMEOUT_MS,
            allowCompression = true,
        )
        return try {
            val status = connection.responseCode
            val raw = HttpSupport.readBody(connection)
            if (status !in 200..299) {
                throw IllegalStateException("Plan Usage 模型列表请求失败（HTTP $status）：${upstreamMessage(raw)}")
            }
            ChatGPTPlanResponses.parseModels(raw)
        } finally {
            connection.disconnect()
        }
    }

    override fun openChat(account: ProviderAccount, openAiBody: String): ChatCall {
        val credential = try {
            credentialOf(account)
        } catch (e: Exception) {
            return FailedChatCall(401, errorBody(e.message ?: "SIWC 凭证无效"))
        }
        if (!credential.canUsePlan) {
            return FailedChatCall(403, errorBody("SIWC 授权未包含 ${ChatGPTPlanAuthClient.PLAN_SCOPE}"))
        }
        val requestedModel = requestedModelOf(openAiBody)
        val accountModels = modelCache.get()?.takeIf { it.accountUid == account.uid }?.models.orEmpty()
        val model = if (requestedModel.isBlank() || requestedModel.equals("auto", ignoreCase = true)) {
            accountModels.firstOrNull()?.id.orEmpty()
        } else {
            resolveModel(requestedModel)
        }
        if (model.isBlank()) return FailedChatCall(400, errorBody("请先刷新当前账号的 ChatGPT Plan 模型目录并选择模型"))
        val payload = try {
            ChatGPTPlanResponses.toResponsesRequest(openAiBody, model)
        } catch (e: Exception) {
            return FailedChatCall(400, errorBody("请求体转换失败：${e.message}"))
        }

        val connection = try {
            HttpSupport.open(
                url = "$API_BASE/responses",
                method = "POST",
                headers = apiHeaders(credential) + mapOf(
                    "Content-Type" to "application/json",
                    "Accept" to "text/event-stream",
                ),
                body = payload,
                connectTimeoutMs = CONNECT_TIMEOUT_MS,
                readTimeoutMs = READ_TIMEOUT_MS,
            )
        } catch (e: Exception) {
            return FailedChatCall(502, errorBody("连接 OpenAI Responses API 失败：${e.message}"))
        }

        val status = try {
            connection.responseCode
        } catch (e: Exception) {
            connection.disconnect()
            return FailedChatCall(502, errorBody("读取 OpenAI Responses API 响应失败：${e.message}"))
        }
        if (status !in 200..299) {
            val raw = HttpSupport.readBody(connection)
            connection.disconnect()
            return FailedChatCall(status, raw)
        }

        val translator = ChatGPTPlanResponses.SseTranslator(model)
        val translated = LineTransformStream(
            source = connection.inputStream,
            transform = { line -> translator.translate(line) },
            onFinish = { translator.onFinish() },
        )
        return if (isStreamingBody(openAiBody)) {
            StreamingChatCall(status, translated) { connection.disconnect() }
        } else {
            try {
                run {
                    val completion = OpenAiSseAggregator.aggregate(translated, model)
                    if (!translator.completed) FailedChatCall(502, errorBody("Responses API 未返回 response.completed"))
                    else if (OpenAiSseAggregator.isEmptyCompletion(completion)) FailedChatCall(502, errorBody("Responses API 返回空响应"))
                    else AggregatedChatCall(status, completion)
                }
            } finally {
                connection.disconnect()
            }
        }
    }

    override fun refreshAccount(account: ProviderAccount, skewSeconds: Long): ProviderAccount? {
        val credential = runCatching { credentialOf(account) }.getOrNull() ?: return null
        if (!credential.hasRefreshToken) return null
        val now = nowMillis()
        val skewMillis = maxOf(REFRESH_LEEWAY_MS, skewSeconds.coerceAtLeast(0L) * 1000L)
        if (!credential.isExpiringWithin(now, skewMillis)) return null
        if (now < (refreshCooldownUntil[account.uid] ?: 0L)) return null

        synchronized(refreshLock) {
            val refreshedAt = lastRefreshed[account.uid] ?: 0L
            if (now - refreshedAt < REFRESH_REUSE_MS) return null
            return try {
                val tokenSet = authClient.refresh(credential.issuedClientId, credential.refreshToken)
                val refreshed = credential.withRefresh(tokenSet, now)
                val updated = account.copy(secret = refreshed.toJson())
                lastRefreshed[account.uid] = now
                refreshCooldownUntil.remove(account.uid)
                hooks?.onAccountUpdated?.invoke(updated)
                if (!refreshed.canUsePlan) {
                    hooks?.onAccountError?.invoke(
                        id,
                        account.uid,
                        UpstreamError(ErrorKind.SESSION_DEAD, "SIWC 授权已不包含 Plan Usage 所需 scope，请重新授权"),
                    )
                }
                hooks?.onLog?.invoke(
                    if (refreshed.canUsePlan) "ChatGPT Plan Usage 账号 ${account.uid} 凭证已轮换"
                    else "ChatGPT Plan Usage 账号 ${account.uid} 的直接使用授权已失效",
                )
                updated
            } catch (e: Exception) {
                refreshCooldownUntil[account.uid] = now + REFRESH_COOLDOWN_MS
                val message = e.message.orEmpty()
                if (message.contains("invalid_refresh_token", ignoreCase = true) ||
                    message.contains("invalid_grant", ignoreCase = true)
                ) {
                    hooks?.onLog?.invoke("ChatGPT Plan Usage 账号 ${account.uid} refresh token 已失效，需要重新登录")
                } else {
                    hooks?.onLog?.invoke("ChatGPT Plan Usage 账号 ${account.uid} 刷新失败：${message.take(120)}")
                }
                null
            }
        }
    }

    override fun classify(status: Int, body: String): UpstreamError {
        val message = upstreamMessage(body)
        return when {
            status == 401 -> UpstreamError(ErrorKind.SESSION_DEAD, "SIWC 登录已失效，请重新登录（$message）")
            status == 403 -> UpstreamError(ErrorKind.SESSION_DEAD, "当前 SIWC 授权没有 Plan Usage 权限，请重新授权：$message")
            status == 429 -> {
                val quota = body.contains("usage_limit", true) ||
                    body.contains("insufficient_quota", true) ||
                    body.contains("quota", true)
                if (quota) UpstreamError(ErrorKind.QUOTA, "Plan Usage 额度已用完：$message")
                else UpstreamError(ErrorKind.SOFT_RATE, "Plan Usage 请求受到限流：$message")
            }
            status in 500..599 -> UpstreamError(ErrorKind.SERVER, "OpenAI Responses API 服务端错误（HTTP $status）")
            status == 404 -> UpstreamError(ErrorKind.NOT_FOUND, "OpenAI Responses API 路由或模型不存在：$message")
            status in 400..499 -> UpstreamError(ErrorKind.CLIENT, "OpenAI Responses API 请求被拒（HTTP $status）：$message")
            else -> UpstreamError(ErrorKind.SERVER, "OpenAI Responses API 未知错误（HTTP $status）")
        }
    }

    override fun creditInfo(account: ProviderAccount): CreditInfo? {
        val credential = runCatching { credentialOf(account) }.getOrNull() ?: return null
        return CreditInfo(
            balance = 0,
            known = false,
            detail = if (credential.canUsePlan) "SIWC · Plan Usage 授权已授予" else "SIWC · 缺少 Plan Usage 授权",
        )
    }

    override fun revokeAccount(account: ProviderAccount): Boolean {
        val credential = runCatching { credentialOf(account) }.getOrNull() ?: return false
        if (!credential.hasRefreshToken) return false
        return try {
            authClient.revokeRefreshToken(credential.issuedClientId, credential.refreshToken)
            hooks?.onLog?.invoke("ChatGPT Plan Usage 账号 ${account.uid} 的 renewable session 已向 OpenAI 撤销")
            true
        } catch (e: Exception) {
            hooks?.onLog?.invoke(
                "ChatGPT Plan Usage 账号 ${account.uid} 已准备本地删除，但远端撤销未确认：${e.message.orEmpty().take(120)}",
            )
            false
        }
    }

    override fun hosts(): List<String> = listOf("auth.openai.com", "api.openai.com")

    private fun credentialOf(account: ProviderAccount): ChatGPTPlanCredential {
        require(account.providerId == id) { "不能把其他 ChatGPT 凭证用于 SIWC Provider" }
        return ChatGPTPlanCredential.fromJson(account.secret)
    }

    private fun digest(value: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)),
    )

    private fun apiHeaders(credential: ChatGPTPlanCredential): Map<String, String> = mapOf(
        "Authorization" to "Bearer ${credential.accessToken}",
        "Accept" to "application/json",
    )

    private fun persistentHostId(): String {
        store.read(HOST_ID_KEY)?.takeIf { it.isNotBlank() }?.let { return it }
        val generated = "urn:uuid:${UUID.randomUUID()}"
        store.write(HOST_ID_KEY, generated)
        store.flush()
        return generated
    }


    private fun upstreamMessage(body: String): String {
        val root = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull() ?: return body.take(180)
        root.getAsJsonObject("error")?.stringOrNull("message")?.takeIf { it.isNotBlank() }?.let { return it }
        root.stringOrNull("detail")?.takeIf { it.isNotBlank() }?.let { return it }
        root.stringOrNull("message")?.takeIf { it.isNotBlank() }?.let { return it }
        return body.take(180)
    }

    private fun errorBody(message: String): String =
        JsonObject().apply { add("error", JsonObject().apply { addProperty("message", message) }) }.toString()

    companion object {
        const val ID = "chatgpt-plan"
        const val DISPLAY_NAME = "ChatGPT Plan Usage"
        const val APP_NAME = "Android AI Gateway"
        const val CALLBACK_PORT = 1456
        const val API_BASE = "https://api.openai.com/v1"
        const val ISSUED_CLIENT_PREFIX = "providers/chatgpt-plan/issued-client/"
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 180_000
        const val MODEL_CACHE_TTL_MS = 30 * 60_000L
        const val LOGIN_TTL_MS = 10 * 60_000L
        const val REFRESH_LEEWAY_MS = 5 * 60_000L
        const val REFRESH_REUSE_MS = 30_000L
        const val REFRESH_COOLDOWN_MS = 60_000L
        const val HOST_ID_KEY = "providers/chatgpt-plan/siwc_host_id"
            }
}
