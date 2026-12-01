package dev.aigw.core.provider.chatgptplan

import dev.aigw.core.provider.FailedChatCall
import dev.aigw.core.provider.ProviderAccount
import dev.aigw.core.store.KeyValueStore
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ChatGPTPlanProviderTest {
    private class MemoryStore : KeyValueStore {
        private val values = linkedMapOf<String, String>()
        override fun read(key: String): String? = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
        override fun keys(prefix: String): List<String> = values.keys.filter { it.startsWith(prefix) }
    }

    private fun query(url: String): Map<String, String> =
        URI(url).rawQuery.orEmpty().split("&").associate {
            val pair = it.split("=", limit = 2)
            URLDecoder.decode(pair[0], StandardCharsets.UTF_8.name()) to
                URLDecoder.decode(pair.getOrElse(1) { "" }, StandardCharsets.UTF_8.name())
        }

    @Test
    fun browserLoginUsesLoopbackAndStableInstallHostIdButNewDynamicRegistration() {
        val store = MemoryStore()
        val provider = ChatGPTPlanProvider(store)
        val first = query(provider.buildAuthUrl())
        val second = query(provider.buildAuthUrl())

        assertEquals("dynamic_agent_client", first["client_id"])
        assertEquals("dynamic_agent_client", second["client_id"])
        assertEquals("http://127.0.0.1:1456/auth/callback", first["redirect_uri"])
        assertEquals(first["ext_agent_host_id"], second["ext_agent_host_id"])
        assertTrue(first["ext_agent_host_id"].orEmpty().startsWith("urn:uuid:"))
        assertNotNull(first["code_challenge"])
        assertEquals("S256", first["code_challenge_method"])
    }

    @Test
    fun reauthorizationReusesSelectedRegistrationAndVerifiedIdentityHints() {
        val store = MemoryStore()
        val provider = ChatGPTPlanProvider(store)
        val identity = ChatGPTPlanIdentityVerifier.Identity(
            issuer = ChatGPTPlanIdentityVerifier.ISSUER,
            subject = "siwc-subject",
            email = "redacted@example.invalid",
            emailVerified = true,
            name = "Test",
        )
        val scopes = setOf(
            "openid",
            "profile",
            "email",
            "offline_access",
            "resource.invoke",
            ChatGPTPlanAuthClient.PLAN_SCOPE,
        )
        val token = ChatGPTPlanAuthClient.TokenSet(
            accessToken = "access",
            refreshToken = "refresh",
            idToken = "verified-id-token",
            tokenType = "Bearer",
            expiresIn = 3600,
            scopes = scopes,
            earliestRefreshAt = null,
            raw = com.google.gson.JsonObject().apply { addProperty("scope", scopes.joinToString(" ")) },
        )
        val credential = ChatGPTPlanCredential.fromVerifiedIdentity("oaiapp_saved", identity, token, 1_000L)
        val account = ProviderAccount(ChatGPTPlanProvider.ID, "uid", "Plan", credential.toJson())

        val firstHost = query(provider.buildAuthUrl())["ext_agent_host_id"]
        val reauthorization = query(provider.buildAuthUrl(account))

        assertEquals("oaiapp_saved", reauthorization["client_id"])
        assertEquals("verified-id-token", reauthorization["id_token_hint"])
        assertEquals("redacted@example.invalid", reauthorization["login_hint"])
        assertTrue(!reauthorization.containsKey("agent_name_hint"))
        assertEquals(firstHost, reauthorization["ext_agent_host_id"])
    }

    @Test
    fun rawAuthorizationCodeCannotBypassStateBoundCallback() {
        val provider = ChatGPTPlanProvider(MemoryStore())
        assertTrue(runCatching { provider.exchangeCode("authorization-code") }.isFailure)
    }

    @Test
    fun appSessionShapeIsNotImportedAndPlanPermissionIsCheckedBeforeNetwork() {
        val provider = ChatGPTPlanProvider(MemoryStore())
        assertEquals(null, provider.importCredentials("""{"access_token":"app-session"}"""))

        val identity = ChatGPTPlanIdentityVerifier.Identity(
            issuer = ChatGPTPlanIdentityVerifier.ISSUER,
            subject = "siwc-subject",
            email = "redacted@example.invalid",
            emailVerified = true,
            name = "Test",
        )
        val scopes = setOf("openid", "resource.invoke")
        val token = ChatGPTPlanAuthClient.TokenSet(
            accessToken = "access",
            refreshToken = "refresh",
            idToken = "id",
            tokenType = "Bearer",
            expiresIn = 3600,
            scopes = scopes,
            earliestRefreshAt = null,
            raw = com.google.gson.JsonObject().apply { addProperty("scope", scopes.joinToString(" ")) },
        )
        val credential = ChatGPTPlanCredential.fromVerifiedIdentity("oaiapp_issued", identity, token, 1_000L)
        val account = ProviderAccount(ChatGPTPlanProvider.ID, "uid", "Plan", credential.toJson())

        assertTrue(provider.listModels(account).models.isEmpty())
        val call = provider.openChat(account, """{"model":"model-a","messages":[{"role":"user","content":"hi"}]}""")
        assertIs<FailedChatCall>(call)
        assertEquals(403, call.status)
    }
}
