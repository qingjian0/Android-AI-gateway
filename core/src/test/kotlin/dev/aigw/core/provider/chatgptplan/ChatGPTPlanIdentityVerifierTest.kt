package dev.aigw.core.provider.chatgptplan

import kotlin.test.Test
import kotlin.test.assertFailsWith

class ChatGPTPlanIdentityVerifierTest {
    @Test
    fun rejectsMalformedJwtBeforeNetworkAccess() {
        val verifier = ChatGPTPlanIdentityVerifier()
        assertFailsWith<IllegalArgumentException> {
            verifier.verify("not-a-jwt", "oaiapp_test", "nonce")
        }
    }

    @Test
    fun rejectsMissingExpectedIdentityInputs() {
        val verifier = ChatGPTPlanIdentityVerifier()
        assertFailsWith<IllegalArgumentException> {
            verifier.verify("a.b.c", "", "nonce")
        }
    }
}
