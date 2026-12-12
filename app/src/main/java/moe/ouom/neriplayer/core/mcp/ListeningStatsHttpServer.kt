package moe.ouom.neriplayer.core.mcp

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.Response.Status
import java.io.DataInputStream
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest
import java.util.concurrent.Semaphore
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking

internal class ListeningStatsHttpServer(
    host: String,
    port: Int,
    private val token: () -> String,
    private val protocol: ListeningStatsProtocol
) : NanoHTTPD(host, port) {
    private val requests = Job()

    init {
        setAsyncRunner(object : DefaultAsyncRunner() {
            private val permits = Semaphore(4)
            override fun exec(handler: ClientHandler) {
                if (permits.tryAcquire()) super.exec(handler) else handler.close()
            }

            override fun closed(handler: ClientHandler) {
                super.closed(handler)
                permits.release()
            }
        })
    }

    override fun serve(session: IHTTPSession): Response {
        if (session.uri != "/mcp") return empty(Status.NOT_FOUND)
        val headers = session.headers
        val origin = headers["origin"]
        if (origin != null && origin != "http://$hostname:$listeningPort") return empty(Status.FORBIDDEN)
        val auth = headers["authorization"].orEmpty()
        if (!MessageDigest.isEqual(auth.toByteArray(), ("Bearer " + token()).toByteArray())) {
            return empty(Status.UNAUTHORIZED).apply { addHeader("WWW-Authenticate", "Bearer") }
        }
        if (session.method != Method.POST) return empty(Status.METHOD_NOT_ALLOWED).apply { addHeader("Allow", "POST") }
        if (headers["content-type"]?.substringBefore(';')?.trim() != "application/json") return empty(Status.UNSUPPORTED_MEDIA_TYPE)
        val version = headers["mcp-protocol-version"]
        if (version != null && version !in supportedMcpVersions) return empty(Status.BAD_REQUEST)
        val size = headers["content-length"]?.toLongOrNull() ?: return empty(Status.LENGTH_REQUIRED)
        if (size !in 1..32768) return empty(Status.PAYLOAD_TOO_LARGE)
        val bytes = ByteArray(size.toInt())
        DataInputStream(session.inputStream).readFully(bytes)
        val body = try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            return empty(Status.BAD_REQUEST)
        }
        val result = runBlocking(requests) { protocol.reply(body) } ?: return empty(Status.ACCEPTED)
        return newFixedLengthResponse(Status.OK, "application/json", result.toString()).apply { closeConnection(true) }
    }

    private fun empty(status: Status): Response = newFixedLengthResponse(status, "text/plain", "").apply {
        closeConnection(true)
    }

    override fun stop() {
        requests.cancel()
        super.stop()
    }
}
