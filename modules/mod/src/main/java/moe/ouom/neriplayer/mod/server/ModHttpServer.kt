package moe.ouom.neriplayer.mod.server

import fi.iki.elonen.NanoHTTPD
import java.io.DataInputStream
import java.io.IOException
import java.net.Socket
import java.nio.charset.CharacterCodingException
import java.util.Base64
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import moe.ouom.neriplayer.mod.broker.LocalAddress
import moe.ouom.neriplayer.mod.manifest.ModServerSpec
import moe.ouom.neriplayer.mod.runtime.ModCallException
import moe.ouom.neriplayer.network.server.BoundedHttpServer

/** 一次等多久。测试里会调短 */
internal class ServerLimits(val readMillis: Long = 10_000, val answerMillis: Long = 20_000, val writeMillis: Long = 30_000)

/**
 * 替模组守着端口：核对来源和密钥、限制大小和时间，合格的请求才变成一条消息交给隔离进程里的脚本
 *
 * 脚本碰不到连接本身，也看不到密钥。出错的细节只写进日志，不回给对方
 */
internal class ModHttpServer(
    private val spec: ModServerSpec,
    private val lan: Boolean,
    key: () -> String,
    private val ports: ModPorts,
    private val limits: ServerLimits,
    private val log: (level: Char, message: String) -> Unit,
    private val open: (path: String) -> ByteArray?,
    private val ask: suspend (JsonObject) -> JsonElement
) : BoundedHttpServer(if (lan) ANY else LOOPBACK, spec.port, MAX_CONNECTIONS, limits.readMillis, "mod-server") {
    private val guard = RequestGuard(spec.open, spec.origins.toSet(), key)
    private val requests = Job()
    val streams = EventStreams(MAX_STREAMS) { allow(limits.writeMillis) }

    /** 开给局域网时监听的是所有网卡，从移动网络和 VPN 进来的在这里拦下 */
    override fun accepts(socket: Socket): Boolean {
        val peer = socket.inetAddress ?: return false
        return peer.isLoopbackAddress || lan && LocalAddress.isLocal(peer) && ports.isLan(socket.localAddress)
    }

    override fun useGzipWhenAccepted(response: Response): Boolean = false

    override fun serve(session: IHTTPSession): Response = try {
        if (session.method !in METHODS) throw RequestRefused(405, "this method is not supported")
        val headers = session.headers
        if (session.method == Method.OPTIONS && PREFLIGHT in headers) preflight(headers) else {
            val reads = session.method == Method.GET || session.method == Method.HEAD
            val admission = guard.admit(headers, session.uri, session.queryParameterString.orEmpty(), reads)
            admission.redirect?.let { return text(307, "").apply { addHeader("Location", it) } }
            val request = describe(session, admission, readBody(session))
            allow(limits.answerMillis + limits.writeMillis)
            val response = respond(session, answer("${session.method} ${admission.path}", request), admission)
            allow(limits.writeMillis)
            response.apply { admission.addTo(this) }
        }
    } catch (refused: RequestRefused) {
        text(refused.status, refused.message.orEmpty()).apply { if (refused.status == 401) addHeader("WWW-Authenticate", "Bearer") }
    }

    override fun stop() {
        requests.cancel()
        streams.close()
        super.stop()
    }

    private fun preflight(headers: Map<String, String>): Response {
        val origin = guard.preflight(headers)
        return text(204, "").apply {
            addHeader("Access-Control-Allow-Origin", origin)
            addHeader("Access-Control-Allow-Methods", METHODS.joinToString())
            addHeader("Access-Control-Allow-Headers", "Authorization, Content-Type")
            addHeader("Access-Control-Allow-Private-Network", "true")
            addHeader("Access-Control-Max-Age", "600")
            addHeader("Vary", "Origin")
        }
    }

    private fun readBody(session: IHTTPSession): ByteArray {
        val headers = session.headers
        if ("transfer-encoding" in headers) throw RequestRefused(411, "send the body with a Content-Length")
        val size = headers["content-length"]?.let { it.toLongOrNull() ?: throw RequestRefused(400, "Content-Length is not a number") } ?: 0
        if (size < 0) throw RequestRefused(400, "Content-Length is not a number")
        if (size > MAX_BODY_BYTES) throw RequestRefused(413, "the body is larger than ${MAX_BODY_BYTES / 1024 / 1024} MB")
        return ByteArray(size.toInt()).also { if (it.isNotEmpty()) DataInputStream(session.inputStream).readFully(it) }
    }

    private fun describe(session: IHTTPSession, admission: Admission, body: ByteArray): JsonObject = buildJsonObject {
        put("method", session.method.name)
        put("path", admission.path)
        put("query", admission.query)
        put("remote", session.remoteIpAddress)
        putJsonObject("headers") { session.headers.forEach { (name, value) -> if (name !in PRIVATE_HEADERS) put(name, value) } }
        val text = try {
            body.decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            null
        }
        if (text != null) put("body", text) else put("bodyBase64", Base64.getEncoder().encodeToString(body))
    }

    private fun answer(what: String, request: JsonObject): ServerAnswer {
        val value = try {
            runBlocking(requests) { withTimeoutOrNull(limits.answerMillis) { ask(request) } }
        } catch (error: ModCallException) {
            log('e', "$what failed: ${error.message}${error.place}")
            throw RequestRefused(500, "the mod could not answer, its log in NeriPlayer says why")
        } catch (error: IOException) {
            log('e', "$what failed: ${error.message}")
            throw RequestRefused(503, "the mod is not available")
        }
        if (value == null) {
            log('e', "$what failed: no answer within ${limits.answerMillis / 1000} s")
            throw RequestRefused(504, "the mod did not answer in time")
        }
        return try {
            ServerAnswer.read(value, open)
        } catch (error: IOException) {
            log('e', "$what failed: ${error.message}")
            throw RequestRefused(500, "the mod could not answer, its log in NeriPlayer says why")
        }
    }

    private fun respond(session: IHTTPSession, answer: ServerAnswer, admission: Admission): Response {
        val response = when {
            answer.stream != null && session.method == Method.GET -> newChunkedResponse(
                status(answer.status), "text/event-stream; charset=utf-8",
                streams.join(answer.stream, answer.first, admission.recheck) ?: throw RequestRefused(503, "too many open streams")
            )
            session.method == Method.HEAD -> empty(answer).apply { addHeader("Content-Length", answer.body.size.toString()) }
            else -> newFixedLengthResponse(status(answer.status), answer.type, answer.body.inputStream(), answer.body.size.toLong())
        }
        return response.protect().apply { answer.headers.forEach(::addHeader) }
    }

    private fun empty(answer: ServerAnswer) = newFixedLengthResponse(status(answer.status), answer.type, ByteArray(0).inputStream(), 0)

    private fun Admission.addTo(response: Response) {
        if (allowedOrigin == null) response.addHeader("Cross-Origin-Resource-Policy", "same-origin") else {
            response.addHeader("Access-Control-Allow-Origin", allowedOrigin)
            response.addHeader("Vary", "Origin")
        }
    }

    private fun text(status: Int, message: String): Response = message.toByteArray().let {
        newFixedLengthResponse(status(status), "text/plain; charset=utf-8", it.inputStream(), it.size.toLong())
    }.protect()

    /** 浏览器不要猜类型、不要存下来、不要把带密钥的地址告诉别的网站和端口 */
    private fun Response.protect() = apply {
        addHeader("Cache-Control", "no-store")
        addHeader("X-Content-Type-Options", "nosniff")
        addHeader("Referrer-Policy", "same-origin")
        addHeader("X-Frame-Options", "SAMEORIGIN")
        closeConnection(true)
    }

    private fun status(code: Int) = object : Response.IStatus {
        override fun getRequestStatus() = code
        override fun getDescription() = "$code ${Response.Status.lookup(code)?.description?.substringAfter(' ') ?: "Answer"}"
    }

    companion object {
        const val LOOPBACK = "127.0.0.1"
        private const val ANY = "0.0.0.0"
        private const val MAX_CONNECTIONS = 12
        private const val MAX_STREAMS = 4
        private const val MAX_BODY_BYTES = 2 * 1024 * 1024
        private const val PREFLIGHT = "access-control-request-method"
        private val METHODS = setOf(
            NanoHTTPD.Method.GET, NanoHTTPD.Method.HEAD, NanoHTTPD.Method.POST, NanoHTTPD.Method.PUT,
            NanoHTTPD.Method.PATCH, NanoHTTPD.Method.DELETE, NanoHTTPD.Method.OPTIONS
        )

        /** 密钥归应用管。后两个是 NanoHTTPD 自己加的，和 remote 重复 */
        private val PRIVATE_HEADERS = setOf("authorization", "cookie", "referer", "remote-addr", "http-client-ip")
    }
}
