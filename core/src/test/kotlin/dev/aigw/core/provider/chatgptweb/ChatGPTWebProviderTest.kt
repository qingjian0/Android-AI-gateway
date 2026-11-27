package dev.aigw.core.provider.chatgptweb

import com.google.gson.JsonParser
import dev.aigw.core.provider.ErrorKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChatGPTWebProviderTest {
    private val provider = ChatGPTWebProvider()

    @Test
    fun `imports raw session token`() {
        val account = provider.importCredentials("session-cookie-value")
        assertNotNull(account)
        assertEquals("chatgpt-web", account.providerId)
        val secret = JsonParser.parseString(account.secret).asJsonObject
        assertEquals("__Secure-next-auth.session-token=session-cookie-value", secret.get("cookie").asString)
    }

    @Test
    fun `imports full cookie header`() {
        val account = provider.importCredentials("Cookie: __Secure-next-auth.session-token=abc; other=value")
        assertNotNull(account)
        val secret = JsonParser.parseString(account.secret).asJsonObject
        assertEquals("__Secure-next-auth.session-token=abc; other=value", secret.get("cookie").asString)
    }

    @Test
    fun `imports cookie json and rejects empty values`() {
        assertNotNull(provider.importCredentials("""{"cookie":"__Secure-next-auth.session-token=abc"}"""))
        assertNotNull(provider.importCredentials("""{"session_token":"abc"}"""))
        assertNull(provider.importCredentials(""))
    }

    @Test
    fun `resolves provider prefixed model ids`() {
        assertEquals("gpt-5.1", provider.resolveModel("auto"))
        assertEquals("gpt-5", provider.resolveModel("chatgpt-web/gpt-5"))
        assertEquals("gpt-4o", provider.resolveModel("models/gpt-4o"))
    }

    @Test
    fun `classifies auth and rate limit failures`() {
        assertEquals(ErrorKind.SESSION_DEAD, provider.classify(401, "").kind)
        assertEquals(ErrorKind.SESSION_DEAD, provider.classify(403, "").kind)
        assertEquals(ErrorKind.SOFT_RATE, provider.classify(429, "").kind)
        assertTrue(provider.classify(503, "").message.contains("503"))
    }
}
