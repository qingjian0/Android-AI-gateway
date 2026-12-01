package dev.aigw.core.provider.chatgptplan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ChatGPTPlanAuthClientTest {
    private val client = ChatGPTPlanAuthClient()
    private val host = "urn:uuid:12345678-1234-4234-8234-123456789abc"

    @Test
    fun firstRegistrationBuildsExactLoopbackAuthorizationRequest() {
        val attempt = client.newAttempt(54321, host)
        val url = client.buildAuthorizationUrl(attempt, "Android AI Gateway")
        assertTrue(url.startsWith(ChatGPTPlanAuthClient.AUTHORIZATION_ENDPOINT))
        assertTrue(url.contains("client_id=dynamic_agent_client"))
        assertTrue(url.contains("127.0.0.1%3A54321%2Fauth%2Fcallback"))
        assertTrue(url.contains("ext_agent_host_id=urn%3Auuid%3A"))
        assertTrue(url.contains("code_challenge_method=S256"))
    }

    @Test
    fun callbackReturnsIssuedClientIdAndCode() {
        val attempt = client.newAttempt(1455, host)
        val callback = client.parseCallback(
            "http://127.0.0.1:1455/auth/callback?code=abc&state=" +
                attempt.state + "&client_id=oaiapp_test"
        )
        assertEquals("oaiapp_test" to "abc", client.validateCallback(attempt, callback))
    }

    @Test
    fun callbackRejectsStateMismatch() {
        val attempt = client.newAttempt(1455, host)
        val callback = client.parseCallback(
            "http://127.0.0.1:1455/auth/callback?code=abc&state=wrong&client_id=oaiapp_test"
        )
        assertFailsWith<IllegalArgumentException> { client.validateCallback(attempt, callback) }
    }

    @Test
    fun reauthorizationReusesIssuedClientId() {
        val attempt = client.newAttempt(1455, host, "oaiapp_existing")
        val url = client.buildAuthorizationUrl(
            attempt,
            "Android AI Gateway",
            idTokenHint = "verified-id-token",
            loginHint = "user@example.invalid",
        )
        assertTrue(url.contains("client_id=oaiapp_existing"))
        assertTrue(url.contains("id_token_hint=verified-id-token"))
        assertTrue(url.contains("login_hint=user%40example.invalid"))
        assertTrue(!url.contains("agent_name_hint"))
    }
    @Test
    fun reauthorizationCallbackMayOmitClientIdButCannotChangeIt() {
        val attempt = client.newAttempt(1456, host, "oaiapp_existing")
        val callback = client.parseCallback(
            "http://127.0.0.1:1456/auth/callback?code=reauth-code&state=" + attempt.state
        )
        assertEquals(
            "oaiapp_existing" to "reauth-code",
            client.validateCallback(attempt, callback),
        )
        val mismatched = client.parseCallback(
            "http://127.0.0.1:1456/auth/callback?code=bad&state=" +
                attempt.state + "&client_id=oaiapp_other"
        )
        assertFailsWith<IllegalArgumentException> { client.validateCallback(attempt, mismatched) }
    }

    @Test
    fun planUsageRequiresGrantedDirectUseScope() {
        val base = ChatGPTPlanAuthClient.TokenSet(
            accessToken = "access",
            refreshToken = "refresh",
            idToken = "id",
            tokenType = "Bearer",
            expiresIn = 3600,
            scopes = setOf("openid", "profile", "email", "resource.invoke"),
            earliestRefreshAt = null,
            raw = com.google.gson.JsonObject(),
        )
        assertTrue(!base.canUsePlan)
        assertTrue(base.copy(scopes = base.scopes + ChatGPTPlanAuthClient.PLAN_SCOPE).canUsePlan)
        assertTrue(
            !base.copy(scopes = setOf("openid", ChatGPTPlanAuthClient.PLAN_SCOPE)).canUsePlan,
        )
    }

}
