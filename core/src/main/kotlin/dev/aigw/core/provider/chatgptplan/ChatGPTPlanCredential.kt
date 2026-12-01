package dev.aigw.core.provider.chatgptplan

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Credential state for the independent Sign in with ChatGPT Plan Usage grant.
 *
 * This type must never contain or accept a ChatGPT Android App Session token.
 * The issued dynamic client ID, subject, scope grant and rotating refresh token
 * belong to this SIWC registration and are persisted together in ProviderAccount.secret.
 */
data class ChatGPTPlanCredential(
    val issuedClientId: String,
    val subject: String,
    val email: String,
    val name: String,
    val accessToken: String,
    val refreshToken: String,
    val idToken: String,
    val expiresAtMillis: Long,
    val scopes: Set<String>,
    val earliestRefreshAt: String? = null,
) {
    val canUsePlan: Boolean
        get() = ChatGPTPlanAuthClient.PLAN_SCOPE in scopes && "resource.invoke" in scopes

    val hasRefreshToken: Boolean
        get() = refreshToken.isNotBlank()

    fun isExpiringWithin(nowMillis: Long, skewMillis: Long): Boolean =
        expiresAtMillis <= 0L || expiresAtMillis - nowMillis <= skewMillis.coerceAtLeast(0L)

    fun toJson(): String = JsonObject().apply {
        addProperty("credential_type", CREDENTIAL_TYPE)
        addProperty("issuer", ISSUER)
        addProperty("resource", RESOURCE)
        addProperty("issued_client_id", issuedClientId)
        addProperty("subject", subject)
        addProperty("email", email)
        addProperty("name", name)
        addProperty("access_token", accessToken)
        addProperty("id_token", idToken)
        addProperty("refresh_token", refreshToken)
        addProperty("expires_at", expiresAtMillis)
        add("scopes", JsonArray().apply { scopes.sorted().forEach { add(it) } })
        earliestRefreshAt?.let { addProperty("earliest_refresh_at", it) }
    }.toString()

    /**
     * Apply a successful refresh response. SIWC refresh is rotating: a replacement
     * refresh token is mandatory and must replace the old value as one credential
     * object. Never fall back to the previous refresh token after a refresh succeeds.
     */
    fun withRefresh(tokenSet: ChatGPTPlanAuthClient.TokenSet, nowMillis: Long): ChatGPTPlanCredential {
        require(tokenSet.accessToken.isNotBlank()) { "SIWC refresh returned no access_token" }
        require(tokenSet.refreshToken.isNotBlank()) { "SIWC refresh returned no replacement refresh_token" }
        require(tokenSet.expiresIn > 0L) { "SIWC refresh returned no valid expires_in" }
        val hasExplicitScope = tokenSet.raw.get("scope")?.takeUnless { it.isJsonNull }?.isJsonPrimitive == true
        val refreshedScopes = if (hasExplicitScope) tokenSet.scopes else scopes
        // Keep the previously verified ID token for id_token_hint; refresh-response ID tokens are not
        // accepted as identity evidence unless independently verified.
        return copy(
            accessToken = tokenSet.accessToken,
            refreshToken = tokenSet.refreshToken,
            expiresAtMillis = if (tokenSet.expiresIn > 0L) nowMillis + tokenSet.expiresIn * 1000L else 0L,
            scopes = refreshedScopes,
            earliestRefreshAt = tokenSet.earliestRefreshAt ?: earliestRefreshAt,
        )
    }

    companion object {
        const val CREDENTIAL_TYPE = "openai_siwc_plan_v1"
        const val ISSUER = "https://auth.openai.com"
        const val RESOURCE = "https://api.openai.com/v1"

        fun fromVerifiedIdentity(
            issuedClientId: String,
            identity: ChatGPTPlanIdentityVerifier.Identity,
            tokenSet: ChatGPTPlanAuthClient.TokenSet,
            nowMillis: Long,
        ): ChatGPTPlanCredential {
            require(issuedClientId.isNotBlank() && issuedClientId != ChatGPTPlanAuthClient.DYNAMIC_CLIENT_ID) {
                "A persisted OpenAI-issued client ID is required"
            }
            require(identity.subject.isNotBlank()) { "Verified SIWC identity has no subject" }
            require(tokenSet.accessToken.isNotBlank()) { "SIWC token response has no access_token" }
            require(tokenSet.refreshToken.isNotBlank()) { "SIWC token response has no refresh_token" }
            require(tokenSet.idToken.isNotBlank()) { "SIWC token response has no id_token" }
            require(tokenSet.expiresIn > 0L) { "SIWC token response has no valid expires_in" }
            return ChatGPTPlanCredential(
                issuedClientId = issuedClientId,
                subject = identity.subject,
                email = identity.email,
                name = identity.name,
                accessToken = tokenSet.accessToken,
                refreshToken = tokenSet.refreshToken,
                idToken = tokenSet.idToken,
                expiresAtMillis = if (tokenSet.expiresIn > 0L) nowMillis + tokenSet.expiresIn * 1000L else 0L,
                scopes = tokenSet.scopes,
                earliestRefreshAt = tokenSet.earliestRefreshAt,
            )
        }

        fun fromJson(raw: String): ChatGPTPlanCredential {
            val obj = JsonParser.parseString(raw).asJsonObject
            require(obj.get("credential_type")?.asString == CREDENTIAL_TYPE) {
                "Not a ChatGPT SIWC Plan Usage credential"
            }
            require(obj.get("issuer")?.asString == ISSUER && obj.get("resource")?.asString == RESOURCE) {
                "SIWC credential issuer or resource mismatch"
            }
            val scopes = obj.getAsJsonArray("scopes")?.map { it.asString }?.toSet().orEmpty()
            return ChatGPTPlanCredential(
                issuedClientId = obj.get("issued_client_id")?.asString.orEmpty(),
                subject = obj.get("subject")?.asString.orEmpty(),
                email = obj.get("email")?.asString.orEmpty(),
                name = obj.get("name")?.asString.orEmpty(),
                accessToken = obj.get("access_token")?.asString.orEmpty(),
                refreshToken = obj.get("refresh_token")?.asString.orEmpty(),
                idToken = obj.get("id_token")?.asString.orEmpty(),
                expiresAtMillis = obj.get("expires_at")?.asLong ?: 0L,
                scopes = scopes,
                earliestRefreshAt = obj.get("earliest_refresh_at")?.takeUnless { it.isJsonNull }?.asString,
            ).also {
                require(it.issuedClientId.isNotBlank() && it.issuedClientId != ChatGPTPlanAuthClient.DYNAMIC_CLIENT_ID) {
                    "SIWC credential has no valid issued client ID"
                }
                require(it.subject.isNotBlank() && it.accessToken.isNotBlank() && it.idToken.isNotBlank()) {
                    "SIWC credential is missing its identity or required tokens"
                }
            }
        }
    }
}
