package dev.aigw.core.gateway

import com.google.gson.JsonParser
import fi.iki.elonen.NanoHTTPD
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * One-shot localhost receiver for the optional Firefox Android extension.
 *
 * It accepts only a bounded JSON POST on IPv4 loopback and requires a short-lived
 * pairing secret in Authorization. The caller owns the secret lifecycle and must
 * stop this server after a successful import or timeout.
 */
class FirefoxCookieBridgeServer(
    port: Int,
    private val pairingSecret: String,
    private val onCookie: (String) -> Boolean,
) : NanoHTTPD("127.0.0.1", port) {

    private val failedAttempts = AtomicInteger(0)
    private val consumed = AtomicBoolean(false)

    fun startServer() {
        start(SOCKET_READ_TIMEOUT_MS, false)
    }

    override fun serve(session: IHTTPSession): Response {
        if (session.uri != PATH) {
            return response(Response.Status.NOT_FOUND, "not found")
        }
        if (session.method == Method.OPTIONS) {
            return response(Response.Status.OK, "")
        }
        if (session.method != Method.POST) {
            return response(Response.Status.NOT_FOUND, "not found")
        }

        if (consumed.get() || failedAttempts.get() >= MAX_FAILED_ATTEMPTS) {
            return response(Response.Status.UNAUTHORIZED, "bridge expired")
        }
        val authorization = session.headers["authorization"].orEmpty()
        if (!constantTimeEquals(authorization, "Bearer $pairingSecret")) {
            if (failedAttempts.incrementAndGet() >= MAX_FAILED_ATTEMPTS) {
                return response(Response.Status.UNAUTHORIZED, "bridge expired")
            }
            return response(Response.Status.UNAUTHORIZED, "invalid pairing code")
        }

        val contentType = session.headers["content-type"].orEmpty()
        if (!contentType.startsWith("application/json", ignoreCase = true)) {
            return response(Response.Status.BAD_REQUEST, "application/json required")
        }

        val length = session.headers["content-length"]?.toLongOrNull() ?: -1L
        if (length !in 1..MAX_BODY_BYTES.toLong()) {
            return response(Response.Status.BAD_REQUEST, "invalid body size")
        }

        return try {
            val files = HashMap<String, String>()
            session.parseBody(files)
            val raw = files["postData"].orEmpty()
            if (raw.toByteArray(StandardCharsets.UTF_8).size > MAX_BODY_BYTES) {
                return response(Response.Status.BAD_REQUEST, "body too large")
            }
            val cookie = JsonParser.parseString(raw).asJsonObject
                .get("cookie")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            if (cookie.isBlank() || cookie.length > MAX_BODY_BYTES ||
                cookie.contains('\n') || cookie.contains('\r') ||
                !cookie.split(';').any { it.trim().substringBefore('=') == SESSION_COOKIE ||
                    it.trim().substringBefore('=').startsWith("$SESSION_COOKIE.") }
            ) {
                return response(Response.Status.BAD_REQUEST, "valid ChatGPT session cookie required")
            }

            if (!consumed.compareAndSet(false, true)) {
                return response(Response.Status.UNAUTHORIZED, "bridge already used")
            }
            val imported = runCatching { onCookie(cookie) }.getOrDefault(false)
            if (imported) {
                response(Response.Status.OK, "imported")
            } else {
                consumed.set(false)
                response(Response.Status.BAD_REQUEST, "account import failed")
            }
        } catch (_: Exception) {
            response(Response.Status.BAD_REQUEST, "invalid request")
        }
    }

    private fun response(status: Response.IStatus, message: String): Response =
        newFixedLengthResponse(status, "text/plain; charset=utf-8", message).apply {
            addHeader("Access-Control-Allow-Origin", "*")
            addHeader("Access-Control-Allow-Methods", "POST, OPTIONS")
            addHeader("Access-Control-Allow-Headers", "Authorization, Content-Type")
            addHeader("Cache-Control", "no-store")
        }

    private fun constantTimeEquals(actual: String, expected: String): Boolean {
        val a = actual.toByteArray(StandardCharsets.UTF_8)
        val b = expected.toByteArray(StandardCharsets.UTF_8)
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }

    private companion object {
        const val PATH = "/v1/chatgpt-cookie"
        const val SESSION_COOKIE = "__Secure-next-auth.session-token"
        const val MAX_BODY_BYTES = 16 * 1024
        const val MAX_FAILED_ATTEMPTS = 5
        const val SOCKET_READ_TIMEOUT_MS = 5_000
    }
}
