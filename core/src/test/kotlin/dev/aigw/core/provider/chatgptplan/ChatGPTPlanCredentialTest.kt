package dev.aigw.core.provider.chatgptplan

import com.google.gson.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChatGPTPlanCredentialTest {
    private val identity = ChatGPTPlanIdentityVerifier.Identity(
        issuer = ChatGPTPlanIdentityVerifier.ISSUER,
        subject = "siwc-subject",
        email = "redacted@example.invalid",
        emailVerified = true,
        name = "Test",
    )

    private fun tokenSet(
        access: String = "siwc-access",
        refresh: String = "siwc-refresh",
        scopes: Set<String> = setOf("openid", "resource.invoke", ChatGPTPlanAuthClient.PLAN_SCOPE),
        expiresIn: Long = 3600,
        raw: JsonObject = JsonObject().apply { addProperty("scope", scopes.joinToString(" ")) },
    ) = ChatGPTPlanAuthClient.TokenSet(
        accessToken = access,
        refreshToken = refresh,
        idToken = "id-token",
        tokenType = "Bearer",
        expiresIn = expiresIn,
        scopes = scopes,
        earliestRefreshAt = null,
        raw = raw,
    )

    @Test
    fun onlyIssuedClientIdCanBecomePersistedCredential() {
        assertFailsWith<IllegalArgumentException> {
            ChatGPTPlanCredential.fromVerifiedIdentity(
                ChatGPTPlanAuthClient.DYNAMIC_CLIENT_ID, identity, tokenSet(), 1_000L,
            )
        }
    }

    @Test
    fun credentialRoundTripsWithExplicitSiwcTypeAndScope() {
        val credential = ChatGPTPlanCredential.fromVerifiedIdentity(
            "oaiapp_issued", identity, tokenSet(), 1_000L,
        )
        val restored = ChatGPTPlanCredential.fromJson(credential.toJson())
        assertEquals("oaiapp_issued", restored.issuedClientId)
        assertEquals("siwc-subject", restored.subject)
        assertEquals("siwc-refresh", restored.refreshToken)
        assertTrue(restored.canUsePlan)
    }

    @Test
    fun appSessionLikeJsonCannotBeImportedAsSiwcCredential() {
        assertFailsWith<IllegalArgumentException> {
            ChatGPTPlanCredential.fromJson(
                """{"access_token":"app-session-token","refresh_token":"app-refresh"}"""
            )
        }
    }

    @Test
    fun refreshAtomicallyReplacesRefreshTokenAndKeepsRegistrationIdentity() {
        val original = ChatGPTPlanCredential.fromVerifiedIdentity(
            "oaiapp_issued", identity, tokenSet(), 1_000L,
        )
        val refreshed = original.withRefresh(
            tokenSet(access = "new-access", refresh = "rotated-refresh", expiresIn = 7200),
            2_000L,
        )
        assertEquals("rotated-refresh", refreshed.refreshToken)
        assertEquals("new-access", refreshed.accessToken)
        assertEquals("oaiapp_issued", refreshed.issuedClientId)
        assertEquals("siwc-subject", refreshed.subject)
        assertEquals(7_202_000L, refreshed.expiresAtMillis)
    }

    @Test
    fun directUseScopeWithoutResourceInvokeIsNotEnough() {
        val credential = ChatGPTPlanCredential.fromVerifiedIdentity(
            "oaiapp_issued",
            identity,
            tokenSet(scopes = setOf("openid", ChatGPTPlanAuthClient.PLAN_SCOPE)),
            1_000L,
        )
        assertFalse(credential.canUsePlan)
    }

    @Test
    fun credentialRejectsWrongIssuerOrResource() {
        val credential = ChatGPTPlanCredential.fromVerifiedIdentity(
            "oaiapp_issued", identity, tokenSet(), 1_000L,
        )
        val wrongIssuer = credential.toJson().replace(
            ChatGPTPlanCredential.ISSUER,
            "https://untrusted.invalid",
        )
        assertFailsWith<IllegalArgumentException> { ChatGPTPlanCredential.fromJson(wrongIssuer) }
        val wrongResource = credential.toJson().replace(
            ChatGPTPlanCredential.RESOURCE,
            "https://chatgpt.com/backend-api",
        )
        assertFailsWith<IllegalArgumentException> { ChatGPTPlanCredential.fromJson(wrongResource) }
    }

    @Test
    fun successfulRefreshWithoutReplacementTokenIsRejected() {
        val original = ChatGPTPlanCredential.fromVerifiedIdentity(
            "oaiapp_issued", identity, tokenSet(), 1_000L,
        )
        assertFailsWith<IllegalArgumentException> {
            original.withRefresh(tokenSet(refresh = ""), 2_000L)
        }
        assertEquals("siwc-refresh", original.refreshToken)
    }

    @Test
    fun absentRefreshScopeRetainsPriorGrantButExplicitScopeReplacesIt() {
        val original = ChatGPTPlanCredential.fromVerifiedIdentity(
            "oaiapp_issued", identity, tokenSet(), 1_000L,
        )
        val withoutScopeField = tokenSet(
            access = "new-access",
            refresh = "rotated",
            scopes = emptySet(),
            raw = JsonObject(),
        )
        assertTrue(original.withRefresh(withoutScopeField, 2_000L).canUsePlan)

        val explicitReducedScope = tokenSet(
            access = "newer-access",
            refresh = "rotated-again",
            scopes = setOf("openid", "resource.invoke"),
        )
        assertFalse(original.withRefresh(explicitReducedScope, 3_000L).canUsePlan)
    }
    @Test
    fun directUseScopeWithoutResourceInvokeIsNotEnough() {
        val original = ChatGPTPlanCredential.fromVerifiedIdentity(
            "oaiapp_issued",
            identity,
            tokenSet(scopes = setOf("openid", ChatGPTPlanAuthClient.PLAN_SCOPE)),
            1_000L,
        )
        assertFalse(original.canUsePlan)
    }

}
