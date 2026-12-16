package com.nuvio.tv.core.server

import com.nuvio.tv.core.diagnostics.NuvioEvents
import fi.iki.elonen.NanoHTTPD
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Local-network HTTP diagnostic server (8096..8105) guarded by a per-session token.
 * Serves redacted stream-screen bundles (`/bundle.json`) and structured event logs (`/events.jsonl`).
 */
class DiagnosticsBundleServer(
    val accessToken: String,
    private val bundleProvider: () -> String?,
    private val eventsProvider: () -> List<String> = { NuvioEvents.snapshot() },
    port: Int
) : NanoHTTPD(port) {

    override fun serve(session: IHTTPSession): Response {
        if (session.method != Method.GET) {
            return jsonResponse(Response.Status.METHOD_NOT_ALLOWED, """{"error":"method_not_allowed"}""")
        }
        if (!isAuthorized(session)) {
            return jsonResponse(Response.Status.FORBIDDEN, """{"error":"forbidden"}""")
        }
        return when (session.uri) {
            "/bundle.json" -> {
                val bundle = runCatching { bundleProvider() }.getOrNull()
                    ?: return jsonResponse(
                        Response.Status.NOT_FOUND,
                        """{"error":"no_snapshot","hint":"Open a stream screen with Latino diagnostics enabled first"}"""
                    )
                jsonResponse(Response.Status.OK, bundle)
            }

            "/events.jsonl" -> {
                val lines = runCatching { eventsProvider() }.getOrDefault(emptyList())
                val body = if (lines.isEmpty()) "" else lines.joinToString("\n") + "\n"
                newFixedLengthResponse(Response.Status.OK, "application/x-ndjson; charset=utf-8", body)
            }

            "/" -> newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", indexHtml(accessToken))

            else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found")
        }
    }

    private fun isAuthorized(session: IHTTPSession): Boolean {
        if (accessToken.isBlank()) return false
        val provided = session.parms["t"] ?: return false
        return MessageDigest.isEqual(
            accessToken.toByteArray(Charsets.UTF_8),
            provided.toByteArray(Charsets.UTF_8)
        )
    }

    private fun jsonResponse(status: Response.Status, body: String): Response =
        newFixedLengthResponse(status, "application/json; charset=utf-8", body)

    companion object {
        private const val TOKEN_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
        private const val TOKEN_LENGTH = 8
        private val random = SecureRandom()

        fun generateToken(): String = buildString(TOKEN_LENGTH) {
            repeat(TOKEN_LENGTH) {
                append(TOKEN_ALPHABET[random.nextInt(TOKEN_ALPHABET.length)])
            }
        }

        fun startOnAvailablePort(
            token: String = generateToken(),
            bundleProvider: () -> String?,
            eventsProvider: () -> List<String> = { NuvioEvents.snapshot() },
            startPort: Int = 8096,
            maxAttempts: Int = 10
        ): DiagnosticsBundleServer? {
            for (port in startPort until startPort + maxAttempts) {
                val server = DiagnosticsBundleServer(
                    accessToken = token,
                    bundleProvider = bundleProvider,
                    eventsProvider = eventsProvider,
                    port = port
                )
                if (runCatching { server.start(SOCKET_READ_TIMEOUT, false) }.isSuccess) {
                    return server
                }
                runCatching { server.stop() }
            }
            return null
        }

        private fun indexHtml(token: String): String = """
            <!doctype html>
            <html lang="en">
            <head><meta charset="utf-8"><title>Nuvio Latino Diagnostics</title></head>
            <body style="font-family:system-ui,sans-serif;background:#111;color:#eee;padding:24px;line-height:1.6;">
              <h2>Nuvio Latino — LAN Diagnostics</h2>
              <p>Downloads contain no private stream URLs, tokens, headers, or ClearKey secrets.</p>
              <ul>
                <li><a style="color:#6ee7b7;" href="/bundle.json?t=$token">bundle.json</a></li>
                <li><a style="color:#6ee7b7;" href="/events.jsonl?t=$token">events.jsonl</a></li>
              </ul>
            </body>
            </html>
        """.trimIndent()
    }
}
