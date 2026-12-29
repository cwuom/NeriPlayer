package moe.ouom.neriplayer.mod.broker

import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.UnknownHostException
import java.nio.charset.Charset
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.NetworkRule
import moe.ouom.neriplayer.mod.runtime.ModCallException
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.trace.TraceSubject
import moe.ouom.neriplayer.network.http.awaitResponse
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

@Serializable
internal data class HttpFetchRequest(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val bodyBase64: String? = null,
    val multipart: List<List<String>>? = null,
    val timeout: Double? = null,
    val binary: Boolean = false,
    /** `manual` 时不跟随跳转，脚本自己读 location */
    val redirect: String? = null
)

@Serializable
internal data class HttpFetchResponse(
    val status: Int,
    val statusText: String,
    val headers: Map<String, String>,
    val url: String,
    val body: String? = null,
    val bodyBase64: String? = null
)

/** 一次请求允许到达的范围，从用户授权算出 */
internal class NetworkScope(val rules: List<NetworkRule>, val localAllowed: Boolean) {
    fun requireAllowed(url: HttpUrl) {
        if (rules.none { it.matches(url.host, url.port) }) {
            throw ModDeniedException(ModPermission.Network, "${url.host} is not in the allowed hosts of this mod")
        }
        if (!localAllowed && LocalAddress.isLocalLiteral(url.host)) throw localDenied(url.host)
    }

    fun localDenied(host: String) =
        ModDeniedException(ModPermission.LocalNetwork, "$host is on this device or the local network")

    companion object {
        fun of(mod: InstalledMod): NetworkScope = NetworkScope(
            rules = mod.allowedHosts(),
            localAllowed = mod.isGranted(ModPermission.LocalNetwork)
        )
    }
}

/** 没连上、连上又断了，和对方太久不答要分开：前一种马上再试多半就好了。不是网络的问题时是 null */
internal fun networkCodeOf(error: Throwable): String? = generateSequence(error) { it.cause }.take(MAX_CAUSES).firstNotNullOfOrNull {
    when (it) {
        is ModDeniedException -> null
        is InterruptedIOException -> ModCallException.TIMEOUT
        is UnknownHostException, is SocketException, is SSLException, is EOFException -> ModCallException.NETWORK
        else -> null
    }
}

private const val MAX_CAUSES = 5

/**
 * 一个模组同时最多有这么多请求
 *
 * 它们几乎都发给同一台服务器，所以一台服务器也给这么多，不在应用里排队。排了队，几个没有回音的就会把后面的堵到超时
 */
internal const val MAX_CONCURRENT_REQUESTS = 32

/**
 * 模组唯一的联网出口
 *
 * 使用单独的客户端：没有 Cookie、没有平台鉴权拦截器，应用自己的登录信息不会被带出去。
 * 重定向由这里逐跳核对，防止白名单里的主机把请求转去别处
 */
internal class ModHttp(baseClient: OkHttpClient, private val connections: LocalConnections) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private val client = baseClient.newBuilder()
        .apply { interceptors().clear(); networkInterceptors().clear() }
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        .followRedirects(false)
        .followSslRedirects(false)
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = MAX_CONCURRENT_REQUESTS })
        .addNetworkInterceptor(::rejectLocalConnection)
        .build()

    /** 每次转去别的地址，在连过去之前先告诉 [onMoved] */
    suspend fun fetch(scope: NetworkScope, input: JsonElement, onMoved: (HttpUrl) -> Unit = {}): JsonElement {
        val message = json.decodeFromJsonElement<HttpFetchRequest>(input)
        val timeout = (message.timeout ?: DEFAULT_TIMEOUT_MILLIS).toLong().coerceIn(1L, MAX_TIMEOUT_MILLIS)
        val callClient = client.newBuilder().callTimeout(timeout, TimeUnit.MILLISECONDS).build()
        var request = build(message, scope)
        var redirectedTo: HttpUrl? = null
        repeat(MAX_REDIRECTS + 1) {
            val step = callClient.newCall(request).awaitResponse { response -> read(request, response, message, redirectedTo) }
            when (step) {
                is Step.Done -> return json.encodeToJsonElement(step.response)
                is Step.Redirect -> {
                    scope.requireAllowed(step.request.url)
                    if (TraceSubject.hostOf(step.request.url) != TraceSubject.hostOf(request.url)) onMoved(step.request.url)
                    request = step.request
                    redirectedTo = step.request.url
                }
            }
        }
        throw IOException("too many redirects")
    }

    private fun build(message: HttpFetchRequest, scope: NetworkScope): Request {
        val url = message.url.toHttpUrlOrNull() ?: throw IOException("invalid url: ${message.url.take(200)}")
        scope.requireAllowed(url)
        val builder = Request.Builder().url(url).tag(NetworkScope::class.java, scope)
        message.headers.forEach { (name, value) -> builder.header(name, value) }
        // 自己声明 Accept-Encoding 会让 OkHttp 不再解压，脚本拿到的就是一段压缩数据
        builder.removeHeader("Accept-Encoding")
        return builder.method(message.method, body(message)).build()
    }

    private fun body(message: HttpFetchRequest): RequestBody? {
        if (message.method == "GET" || message.method == "HEAD") return null
        return message.multipart?.let(::multipart) ?: content(message).toRequestBody(contentType(message))
    }

    private fun multipart(parts: List<List<String>>): RequestBody {
        val builder = MultipartBody.Builder().setType(MultipartBody.FORM)
        parts.forEach { (name, value) -> builder.addFormDataPart(name, value) }
        return builder.build()
    }

    private fun content(message: HttpFetchRequest): ByteArray {
        val bytes = message.bodyBase64?.let(Base64.getDecoder()::decode)
            ?: message.body.orEmpty().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_REQUEST_BYTES) throw IOException("request body is too large")
        return bytes
    }

    private fun contentType(message: HttpFetchRequest): MediaType? =
        message.headers.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value?.toMediaTypeOrNull()

    private sealed interface Step {
        class Done(val response: HttpFetchResponse) : Step
        class Redirect(val request: Request) : Step
    }

    private fun read(request: Request, response: Response, message: HttpFetchRequest, redirectedTo: HttpUrl?): Step {
        val binary = message.binary
        if (message.redirect != MANUAL_REDIRECT) redirect(request, response)?.let { return Step.Redirect(it) }
        val described = describe(request, response, redirectedTo)
        // 有的接口直接跳转到歌曲文件，脚本要的只是最后的地址，整首歌不用下载
        if (redirectedTo != null && !binary && isMedia(response)) return Step.Done(described.copy(body = ""))
        val source = response.body.source()
        if (source.request(MAX_RESPONSE_BYTES + 1L)) throw IOException("response body is too large")
        val bytes = source.readByteArray()
        return Step.Done(if (binary) described.copy(bodyBase64 = encode(bytes)) else described.withText(bytes, charsetOf(response)))
    }

    private fun isMedia(response: Response): Boolean = response.body.contentType()?.type in MEDIA_TYPES

    private fun charsetOf(response: Response): Charset =
        response.body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8

    /** 当文字读会丢内容时，把原始字节一起带上 */
    private fun HttpFetchResponse.withText(bytes: ByteArray, charset: Charset): HttpFetchResponse {
        val text = decode(bytes, charset)
        val lossless = charset == Charsets.UTF_8 && text.toByteArray().contentEquals(bytes)
        return copy(body = text, bodyBase64 = if (lossless) null else encode(bytes))
    }

    private fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun describe(request: Request, response: Response, redirectedTo: HttpUrl?): HttpFetchResponse {
        val headers = response.headers.names().associate { name ->
            name.lowercase() to response.headers.values(name).joinToString(", ")
        }
        return HttpFetchResponse(
            status = response.code,
            statusText = response.message,
            // 洛雪桌面版不跟随跳转，脚本会自己读 location；这里已经跟到底了，把最后一次的地址留给它
            headers = if (redirectedTo == null) headers else mapOf("location" to redirectedTo.toString()) + headers,
            url = request.url.toString()
        )
    }

    private fun decode(bytes: ByteArray, charset: Charset): String = String(bytes, charset).removePrefix("\uFEFF")

    private fun redirect(request: Request, response: Response): Request? {
        if (response.code !in REDIRECT_CODES) return null
        val target = response.header("Location")?.let(request.url::resolve) ?: return null
        val builder = request.newBuilder().url(target)
        if (response.code in BODY_KEEPING_CODES) requireEncryptedBody(request, target)
        else if (request.method != "HEAD") builder.method("GET", null)
        // 换了主机就不再带上原来的凭据，和浏览器一致
        if (!isSameServer(target, request.url)) builder.removeHeader("Authorization").removeHeader("Cookie")
        return builder.build()
    }

    /** 加密发出去的登录表单，不能因为一次跳转就明文再发一遍 */
    private fun requireEncryptedBody(request: Request, target: HttpUrl) {
        if (request.body != null && request.url.isHttps && !target.isHttps) throw IOException("redirect would resend the body without encryption")
    }

    private fun isSameServer(first: HttpUrl, second: HttpUrl) =
        first.scheme == second.scheme && first.host == second.host && first.port == second.port

    /** 在发出请求内容之前核对真实地址 */
    private fun rejectLocalConnection(chain: Interceptor.Chain): Response {
        val scope = checkNotNull(chain.request().tag(NetworkScope::class.java)) { "missing network scope" }
        if (!scope.localAllowed && connections.isLocal(checkNotNull(chain.connection()))) throw scope.localDenied(chain.request().url.host)
        return chain.proceed(chain.request())
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 15_000.0
        const val MAX_TIMEOUT_MILLIS = 60_000L
        const val MAX_REDIRECTS = 5
        const val MANUAL_REDIRECT = "manual"
        val MEDIA_TYPES = setOf("audio", "video")
        const val MAX_REQUEST_BYTES = 2 * 1024 * 1024
        const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        val BODY_KEEPING_CODES = setOf(307, 308)
    }
}
