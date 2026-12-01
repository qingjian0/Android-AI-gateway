package dev.aigw.core.provider.chatgptplan

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * OAuth wire protocol for OpenAI's Sign in with ChatGPT local/open-source app flow.
 * ID-token verification and encrypted persistence are deliberately delegated to the caller.
 */
class ChatGPTPlanAuthClient(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 20_000,
) {
    data class Pkce(val verifier: String, val challenge: String)
    data class Attempt(
        val state: String,
        val nonce: String,
        val pkce: Pkce,
        val redirectUri: String,
        val hostId: String,
        val expectedClientId: String?,
    )
    data class Callback(
        val code: String?,
        val state: String?,
        val clientId: String?,
        val error: String?,
        val errorDescription: String?,
    )
    data class TokenSet(
        val accessToken: String,
        val refreshToken: String,
        val idToken: String,
        val tokenType: String,
        val expiresIn: Long,
        val scopes: Set<String>,
        val earliestRefreshAt: String?,
        val raw: JsonObject,
    ) {
        val canUsePlan: Boolean get() = PLAN_SCOPE in scopes && RESOURCE_INVOKE_SCOPE in scopes
    }

    fun newAttempt(port: Int, hostId: String, issuedClientId: String? = null): Attempt {
        require(port in 1..65535)
        require(hostId.startsWith("urn:uuid:") ||
            hostId.startsWith("urn:ietf:params:oauth:jwk-thumbprint:") ||
            hostId.startsWith("did:key:"))
        val verifier = random(32)
        val challenge = base64Url(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(StandardCharsets.US_ASCII))
        )
        return Attempt(
            state = random(24),
            nonce = random(24),
            pkce = Pkce(verifier, challenge),
            redirectUri = "http://127.0.0.1:" + port + CALLBACK_PATH,
            hostId = hostId,
            expectedClientId = issuedClientId?.takeIf { it.isNotBlank() },
        )
    }

    fun buildAuthorizationUrl(
        attempt: Attempt,
        appName: String,
        idTokenHint: String? = null,
        loginHint: String? = null,
    ): String {
        require(appName.isNotBlank())
        val firstRegistration = attempt.expectedClientId == null
        val params = linkedMapOf(
            "client_id" to (attempt.expectedClientId ?: DYNAMIC_CLIENT_ID),
            "ext_agent_host_id" to attempt.hostId,
            "response_type" to "code",
            "redirect_uri" to attempt.redirectUri,
            "scope" to REQUESTED_SCOPES,
            "resource" to RESOURCE,
            "state" to attempt.state,
            "nonce" to attempt.nonce,
            "code_challenge_method" to "S256",
            "code_challenge" to attempt.pkce.challenge,
        )
        if (firstRegistration) params["agent_name_hint"] = appName
        if (!firstRegistration) {
            idTokenHint?.takeIf { it.isNotBlank() }?.let { params["id_token_hint"] = it }
            loginHint?.takeIf { it.isNotBlank() }?.let { params["login_hint"] = it }
        }
        return AUTHORIZATION_ENDPOINT + "?" + params.entries.joinToString("&") {
            encode(it.key) + "=" + encode(it.value)
        }
    }

    fun parseCallback(callbackUrl: String): Callback {
        val uri = URI(callbackUrl)
        require(uri.scheme == "http" && uri.host == "127.0.0.1")
        require(uri.path == CALLBACK_PATH)
        val params = uri.rawQuery.orEmpty().split("&").filter { it.isNotBlank() }.associate {
            val pair = it.split("=", limit = 2)
            decode(pair[0]) to decode(pair.getOrElse(1) { "" })
        }
        return Callback(
            code = params["code"],
            state = params["state"],
            clientId = params["client_id"],
            error = params["error"],
            errorDescription = params["error_description"],
        )
    }

    /** Returns the issued client ID; callers must persist it before exchanging the code. */
    fun validateCallback(attempt: Attempt, callback: Callback): Pair<String, String> {
        require(callback.state == attempt.state) { "OAuth state mismatch" }
        callback.error?.let {
            throw IllegalStateException("OpenAI authorization failed: " + it +
                callback.errorDescription?.let { detail -> " (" + detail + ")" }.orEmpty())
        }
        val code = callback.code?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("OAuth callback did not contain code")
        val clientId = if (attempt.expectedClientId == null) {
            callback.clientId?.takeIf { it.isNotBlank() && it != DYNAMIC_CLIENT_ID }
                ?: throw IllegalStateException("Dynamic registration did not return an issued client_id")
        } else {
            require(callback.clientId.isNullOrBlank() || callback.clientId == attempt.expectedClientId)
            attempt.expectedClientId
        }
        return clientId to code
    }

    fun exchangeCode(clientId: String, code: String, verifier: String, redirectUri: String): TokenSet {
        require(clientId.isNotBlank() && clientId != DYNAMIC_CLIENT_ID)
        require(redirectUri.startsWith("http://127.0.0.1:") && redirectUri.endsWith(CALLBACK_PATH))
        return tokenRequest(linkedMapOf(
            "grant_type" to "authorization_code",
            "client_id" to clientId,
            "code" to code,
            "code_verifier" to verifier,
            "redirect_uri" to redirectUri,
            "resource" to RESOURCE,
        ))
    }

    fun refresh(clientId: String, refreshToken: String): TokenSet {
        require(clientId.isNotBlank() && clientId != DYNAMIC_CLIENT_ID)
        require(refreshToken.isNotBlank())
        val rotated = tokenRequest(linkedMapOf(
            "grant_type" to "refresh_token",
            "client_id" to clientId,
            "refresh_token" to refreshToken,
            "resource" to RESOURCE,
        ))
        require(rotated.refreshToken.isNotBlank()) {
            "Refresh response did not include the replacement refresh_token"
        }
        return rotated
    }

    /** Revokes the renewable session using the endpoint published by OpenID discovery. */
    fun revokeRefreshToken(clientId: String, refreshToken: String) {
        require(clientId.isNotBlank() && clientId != DYNAMIC_CLIENT_ID)
        require(refreshToken.isNotBlank())
        val form = linkedMapOf(
            "token" to refreshToken,
            "token_type_hint" to "refresh_token",
            "client_id" to clientId,
        )
        var lastError: Exception? = null
        for (attempt in 0..2) {
            try {
                val discovery = getJson(OPENID_CONFIGURATION_URL)
                val endpoint = discovery.get("revocation_endpoint")?.asString
                    ?.takeIf { it.startsWith("https://auth.openai.com/") }
                    ?: throw IllegalStateException("OpenAI discovery did not provide a trusted revocation endpoint")
                postForm(endpoint, form)
                return
            } catch (e: Exception) {
                lastError = e
                val status = Regex("HTTP (\\d+)").find(e.message.orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull()
                val retryable = status == null || status >= 500
                if (!retryable || attempt == 2) throw e
                try {
                    Thread.sleep(250L * (1 shl attempt))
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IllegalStateException("SIWC revocation retry interrupted", interrupted)
                }
            }
        }
        throw lastError ?: IllegalStateException("SIWC session revocation failed")
    }

    private fun getJson(url: String): JsonObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.setRequestProperty("Accept", "application/json")
        try {
            val status = connection.responseCode
            val raw = if (status in 200..299) {
                connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            } else {
                throw IllegalStateException("OpenAI discovery failed (HTTP " + status + ")")
            }
            return JsonParser.parseString(raw).asJsonObject
        } finally {
            connection.disconnect()
        }
    }

    private fun postForm(url: String, form: Map<String, String>) {
        val body = form.entries.joinToString("&") { encode(it.key) + "=" + encode(it.value) }
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.requestMethod = "POST"
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        try {
            connection.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
            val status = connection.responseCode
            require(status in 200..299) { "OpenAI session revocation failed (HTTP " + status + ")" }
        } finally {
            connection.disconnect()
        }
    }

    private fun tokenRequest(form: Map<String, String>): TokenSet {
        val body = form.entries.joinToString("&") { encode(it.key) + "=" + encode(it.value) }
        val connection = URL(TOKEN_ENDPOINT).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.requestMethod = "POST"
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        connection.setRequestProperty("Accept", "application/json")
        try {
            connection.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()
            if (status !in 200..299) {
                val message = json?.get("error_description")?.asString
                    ?: json?.get("error")?.asString ?: raw.take(240)
                throw IllegalStateException("OpenAI token request failed (HTTP " + status + "): " + message)
            }
            val obj = json ?: throw IllegalStateException("OpenAI token endpoint returned invalid JSON")
            fun required(name: String) = obj.get(name)?.takeIf { !it.isJsonNull }?.asString
                ?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("OpenAI token response is missing " + name)
            val scope = obj.get("scope")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
            return TokenSet(
                accessToken = required("access_token"),
                refreshToken = obj.get("refresh_token")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                idToken = obj.get("id_token")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                tokenType = obj.get("token_type")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                expiresIn = obj.get("expires_in")?.takeIf { !it.isJsonNull }?.asLong ?: 0L,
                scopes = scope.split(Regex("\\s+")).filter { it.isNotBlank() }.toSet(),
                earliestRefreshAt = obj.get("earliest_refresh_at")?.takeIf { !it.isJsonNull }?.asString,
                raw = obj,
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun random(size: Int): String =
        base64Url(ByteArray(size).also { SecureRandom().nextBytes(it) })
    private fun base64Url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8.name())
    private fun decode(value: String): String = URLDecoder.decode(value, StandardCharsets.UTF_8.name())

    companion object {
        const val AUTHORIZATION_ENDPOINT = "https://auth.openai.com/api/accounts/authorize"
        const val TOKEN_ENDPOINT = "https://auth.openai.com/api/accounts/oauth/token"
        const val OPENID_CONFIGURATION_URL = "https://auth.openai.com/.well-known/openid-configuration"
        const val RESOURCE = "https://api.openai.com/v1"
        const val DYNAMIC_CLIENT_ID = "dynamic_agent_client"
        const val CALLBACK_PATH = "/auth/callback"
        const val PLAN_SCOPE = "chatgpt.tokens.use.direct"
        const val RESOURCE_INVOKE_SCOPE = "resource.invoke"
        const val REQUESTED_SCOPES =
            "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"
    }
}
