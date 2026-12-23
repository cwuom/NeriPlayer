package okhttp3

import java.io.Closeable
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.Buffer
import okio.BufferedSource

object Credentials {
    /** 用户名和密码按 Latin-1 编码，与安卓端发给同一台服务器的内容一致 */
    fun basic(username: String, password: String): String =
        "Basic " + Base64.getEncoder().encodeToString(java.nio.charset.Charset.ISO_8859_1.encode("$username:$password"))
}

class MediaType private constructor(private val text: String) {
    fun parameter(name: String): String? = text.split(';').drop(1).map(String::trim)
        .firstOrNull { it.substringBefore('=').trim().equals(name, ignoreCase = true) }
        ?.substringAfter('=', "")?.trim()?.removeSurrounding("\"")

    fun charset(default: java.nio.charset.Charset): java.nio.charset.Charset =
        parameter("charset")?.let { runCatching { java.nio.charset.Charset.forName(it) }.getOrNull() } ?: default

    override fun toString(): String = text

    companion object {
        fun String.toMediaType(): MediaType = MediaType(this)
    }
}

class RequestBody private constructor(internal val bytes: ByteArray, internal val contentType: MediaType?) {
    companion object {
        fun String.toRequestBody(contentType: MediaType? = null): RequestBody = RequestBody(encodeToByteArray(), contentType)
        fun ByteArray.toRequestBody(contentType: MediaType? = null): RequestBody = RequestBody(this, contentType)
    }
}

class Request internal constructor(val url: HttpUrl, val method: String, internal val headers: List<Pair<String, String>>, val body: RequestBody?) {
    fun header(name: String): String? = headers.lastOrNull { it.first.equals(name, ignoreCase = true) }?.second

    class Builder {
        private var url: HttpUrl? = null
        private var method = "GET"
        private var body: RequestBody? = null
        private val headers = ArrayList<Pair<String, String>>()

        /** 长连接的地址也按 http 处理，与 OkHttp 相同 */
        fun url(url: String): Builder = url((if (url.startsWith("ws:", true) || url.startsWith("wss:", true)) "http" + url.drop(2) else url).toHttpUrl())
        fun url(url: HttpUrl): Builder = apply { this.url = url }

        fun header(name: String, value: String): Builder = apply {
            require('\n' !in value && '\r' !in value) { "Unexpected line break in header $name" }
            headers.removeAll { it.first.equals(name, ignoreCase = true) }
            headers += name to value
        }

        fun get(): Builder = method("GET", null)
        fun delete(): Builder = method("DELETE", null)
        fun put(body: RequestBody): Builder = method("PUT", body)
        fun post(body: RequestBody): Builder = method("POST", body)
        fun patch(body: RequestBody): Builder = method("PATCH", body)

        fun method(method: String, body: RequestBody?): Builder = apply {
            this.method = method
            this.body = body
        }

        fun build(): Request = Request(checkNotNull(url) { "url == null" }, method, headers.toList(), body)
    }
}

class ResponseBody internal constructor(private val bytes: ByteArray, private val length: Long, private val type: String?) : Closeable {
    private val buffer = Buffer().write(bytes)

    fun contentLength(): Long = length
    fun contentType(): MediaType? = type?.let { with(MediaType) { it.toMediaType() } }
    fun source(): BufferedSource = buffer
    fun string(): String = buffer.readUtf8()
    fun bytes(): ByteArray = buffer.readByteArray()
    fun byteStream(): java.io.InputStream = java.io.ByteArrayInputStream(bytes())
    override fun close() = Unit
}

class Response internal constructor(val request: Request, val code: Int, internal val headers: Map<String, String>, val body: ResponseBody) : Closeable {
    val isSuccessful: Boolean get() = code in 200..299
    /** HTTP/2 起状态行没有文字，这里一律留空 */
    val message: String get() = ""
    val isRedirect: Boolean get() = code in 300..303 || code == 307 || code == 308

    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    /** 正文早已收全，上限由网络层把关 */
    fun peekBody(@Suppress("UNUSED_PARAMETER") byteCount: Long): ResponseBody = body
    fun newBuilder(): Builder = Builder(this)
    override fun close() = body.close()

    class Builder internal constructor(private val response: Response) {
        private var code = response.code
        fun code(code: Int): Builder = apply { this.code = code }
        fun build(): Response = Response(response.request, code, response.headers, response.body)
    }
}

class CallTimeout internal constructor() {
    internal var milliseconds = 0L
    fun timeout(amount: Long, unit: TimeUnit): CallTimeout = apply { milliseconds = unit.toMillis(amount) }
}

interface Callback {
    fun onFailure(call: Call, e: IOException)
    fun onResponse(call: Call, response: Response)
}
