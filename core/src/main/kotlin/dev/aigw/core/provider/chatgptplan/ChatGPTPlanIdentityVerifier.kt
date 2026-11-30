package dev.aigw.core.provider.chatgptplan

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

/**
 * Verifies OpenAI ID tokens using only the configured OpenAI JWKS endpoint.
 * Never follows key URLs supplied by an untrusted JWT header or payload.
 */
class ChatGPTPlanIdentityVerifier(
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 8_000,
) {
    data class Identity(
        val issuer: String,
        val subject: String,
        val email: String,
        val emailVerified: Boolean,
        val name: String,
    )

    @Volatile
    private var cachedKeys: Map<String, RSAPublicKey> = emptyMap()

    fun verify(idToken: String, expectedClientId: String, expectedNonce: String): Identity {
        require(idToken.isNotBlank() && expectedClientId.isNotBlank() && expectedNonce.isNotBlank())
        val parts = idToken.split('.')
        require(parts.size == 3) { "Malformed ID token" }
        val header = decodeJson(parts[0])
        require(header.get("alg")?.asString == "RS256") { "Unsupported ID token signing algorithm" }
        val kid = header.get("kid")?.asString?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("ID token header has no key id")
        val key = findKey(kid)
        val verifier = Signature.getInstance("SHA256withRSA")
        verifier.initVerify(key)
        verifier.update((parts[0] + "." + parts[1]).toByteArray(StandardCharsets.US_ASCII))
        require(verifier.verify(decodeBase64Url(parts[2]))) { "ID token signature is invalid" }

        val claims = decodeJson(parts[1])
        val issuer = claims.string("iss")
        require(issuer == ISSUER) { "Unexpected ID token issuer" }
        val audiences = claims.audiences()
        require(expectedClientId in audiences) { "ID token audience does not match issued client ID" }
        if (audiences.size > 1) {
            require(claims.string("azp") == expectedClientId) { "ID token authorized party mismatch" }
        }
        val now = nowSeconds()
        val expiresAt = claims.get("exp")?.asLong ?: 0L
        require(expiresAt > now - CLOCK_SKEW_SECONDS) { "ID token has expired" }
        val issuedAt = claims.get("iat")?.asLong ?: 0L
        require(issuedAt > 0L && issuedAt <= now + CLOCK_SKEW_SECONDS) { "Invalid ID token issued-at time" }
        claims.get("nbf")?.takeIf { !it.isJsonNull }?.asLong?.let {
            require(it <= now + CLOCK_SKEW_SECONDS) { "ID token is not active yet" }
        }
        require(claims.string("nonce") == expectedNonce) { "ID token nonce mismatch" }
        val subject = claims.string("sub")
        require(subject.isNotBlank()) { "ID token has no subject" }
        return Identity(
            issuer = issuer,
            subject = subject,
            email = claims.string("email"),
            emailVerified = claims.get("email_verified")?.takeIf { !it.isJsonNull }?.asBoolean ?: false,
            name = claims.string("name"),
        )
    }

    private fun findKey(kid: String): RSAPublicKey {
        cachedKeys[kid]?.let { return it }
        synchronized(this) {
            cachedKeys[kid]?.let { return it }
            val refreshed = loadKeys()
            cachedKeys = refreshed
            return refreshed[kid] ?: throw IllegalArgumentException("OpenAI JWKS has no signing key for kid")
        }
    }

    private fun loadKeys(): Map<String, RSAPublicKey> {
        val connection = URL(JWKS_URL).openConnection() as HttpURLConnection
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.setRequestProperty("Accept", "application/json")
        try {
            val status = connection.responseCode
            require(status in 200..299) { "Unable to load OpenAI JWKS (HTTP " + status + ")" }
            val raw = connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            val keys = JsonParser.parseString(raw).asJsonObject.getAsJsonArray("keys")
            return keys.mapNotNull { element ->
                val jwk = element.asJsonObject
                if (jwk.get("kty")?.asString != "RSA" ||
                    jwk.get("use")?.asString?.let { it != "sig" } == true ||
                    jwk.get("alg")?.asString?.let { it != "RS256" } == true) {
                    return@mapNotNull null
                }
                val kid = jwk.get("kid")?.asString?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val modulus = BigInteger(1, decodeBase64Url(jwk.get("n").asString))
                val exponent = BigInteger(1, decodeBase64Url(jwk.get("e").asString))
                val publicKey = KeyFactory.getInstance("RSA")
                    .generatePublic(RSAPublicKeySpec(modulus, exponent)) as RSAPublicKey
                kid to publicKey
            }.toMap()
        } finally {
            connection.disconnect()
        }
    }

    private fun decodeJson(segment: String): JsonObject =
        JsonParser.parseString(String(decodeBase64Url(segment), StandardCharsets.UTF_8)).asJsonObject

    private fun decodeBase64Url(value: String): ByteArray =
        Base64.getUrlDecoder().decode(value)

    private fun JsonObject.string(name: String): String =
        get(name)?.takeIf { !it.isJsonNull }?.asString.orEmpty()

    private fun JsonObject.audiences(): Set<String> {
        val value = get("aud") ?: return emptySet()
        return if (value.isJsonArray) value.asJsonArray.map { it.asString }.toSet()
        else setOf(value.asString)
    }

    companion object {
        const val ISSUER = "https://auth.openai.com"
        const val JWKS_URL = "https://auth.openai.com/.well-known/jwks.json"
        const val CLOCK_SKEW_SECONDS = 5L
    }
}
