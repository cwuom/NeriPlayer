package okhttp3

import java.io.Closeable
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass
import moe.ouom.neriplayer.kmp.jdk.inputStream
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.Buffer
import okio.BufferedSource

object Credentials {
    /** 用户名和密码按 Latin-1 编码，与安卓端发给同一台服务器的内容一致 */
    fun basic(username: String, password: String): String =
        "Basic " + Base64.getEncoder().encodeToString(java.nio.charset.Charset.ISO_8859_1.encode("$username:$password"))
}

class MediaType private constructor(private val text: String) {
    val type: String get() = text.substringBefore('/').lowercase()

    fun parameter(name: String): String? = text.split(';').drop(1).map(String::trim)
        .firstOrNull { it.substringBefore('=').trim().equals(name, ignoreCase = true) }
        ?.substringAfter('=', "")?.trim()?.removeSurrounding("\"")

    fun charset(default: java.nio.charset.Charset): java.nio.charset.Charset =
        parameter("charset")?.let { runCatching { java.nio.charset.Charset.forName(it) }.getOrNull() } ?: default

    override fun toString(): String = text

    companion object {
        private val pattern = Regex("[A-Za-z0-9!#$%&'*+.^_`{|}~-]+/[A-Za-z0-9!#$%&'*+.^_`{|}~-]+(?:\\s*;.*)?")

        fun String.toMediaType(): MediaType = MediaType(this)
        fun String.toMediaTypeOrNull(): MediaType? = if (pattern.matches(this)) MediaType(this) else null
    }
}

open class RequestBody internal constructor(internal val bytes: ByteArray, internal val contentType: MediaType?) {
    companion object {
        fun String.toRequestBody(contentType: MediaType? = null): RequestBody = RequestBody(encodeToByteArray(), contentType)
        fun ByteArray.toRequestBody(contentType: MediaType? = null): RequestBody = RequestBody(this, contentType)
    }
}

/** 只支持文本字段，在内存里直接拼好 */
class MultipartBody private constructor(bytes: ByteArray, type: MediaType) : RequestBody(bytes, type) {
    class Builder {
        private val boundary = java.util.UUID.randomUUID().toString()
        private var type = FORM
        private val content = StringBuilder()

        fun setType(type: MediaType): Builder = apply { this.type = type }

        fun addFormDataPart(name: String, value: String): Builder = apply {
            val quoted = name.replace("\n", "%0A").replace("\r", "%0D").replace("\"", "%22")
            content.append("--$boundary\r\nContent-Disposition: form-data; name=\"$quoted\"\r\n\r\n$value\r\n")
        }

        fun build(): MultipartBody {
            check(content.isNotEmpty()) { "Multipart body must have at least one part." }
            return MultipartBody("$content--$boundary--\r\n".encodeToByteArray(), with(MediaType) { "$type; boundary=$boundary".toMediaType() })
        }
    }

    companion object {
        val FORM: MediaType = with(MediaType) { "multipart/form-data".toMediaType() }
    }
}

class Headers internal constructor(internal val pairs: List<Pair<String, String>>) {
    operator fun get(name: String): String? = pairs.lastOrNull { it.first.equals(name, ignoreCase = true) }?.second
    fun values(name: String): List<String> = pairs.filter { it.first.equals(name, ignoreCase = true) }.map { it.second }
    fun names(): Set<String> = pairs.distinctBy { it.first.lowercase() }.mapTo(LinkedHashSet()) { it.first }

    companion object {
        fun headersOf(vararg namesAndValues: String): Headers = Headers(namesAndValues.toList().chunked(2) { (name, value) -> name to value })
    }
}

class Request internal constructor(
    val url: HttpUrl,
    val method: String,
    val headers: Headers,
    val body: RequestBody?,
    private val tags: Map<KClass<*>, Any>
) {
    fun header(name: String): String? = headers[name]

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> tag(type: KClass<T>): T? = tags[type] as T?
    fun newBuilder(): Builder = Builder(this)

    class Builder() {
        private var url: HttpUrl? = null
        private var method = "GET"
        private var body: RequestBody? = null
        private val headers = ArrayList<Pair<String, String>>()
        private val tags = HashMap<KClass<*>, Any>()

        internal constructor(request: Request) : this() {
            url = request.url
            method = request.method
            body = request.body
            headers += request.headers.pairs
            tags += request.tags
        }

        /** 长连接的地址也按 http 处理，与 OkHttp 相同 */
        fun url(url: String): Builder = url((if (url.startsWith("ws:", true) || url.startsWith("wss:", true)) "http" + url.drop(2) else url).toHttpUrl())
        fun url(url: HttpUrl): Builder = apply { this.url = url }

        fun header(name: String, value: String): Builder = removeHeader(name).addHeader(name, value)

        fun addHeader(name: String, value: String): Builder = apply {
            require(name.isNotEmpty() && name.all { it in '!'..'~' && it != ':' }) { "Unexpected char in header name: $name" }
            require(value.none { it != '\t' && it !in ' '..'~' }) { "Unexpected char in $name value" }
            headers += name to value
        }

        fun removeHeader(name: String): Builder = apply { headers.removeAll { it.first.equals(name, ignoreCase = true) } }
        fun <T : Any> tag(type: KClass<in T>, tag: T?): Builder = apply { if (tag == null) tags.remove(type) else tags[type] = tag }

        fun get(): Builder = method("GET", null)
        fun head(): Builder = method("HEAD", null)
        fun delete(): Builder = method("DELETE", null)
        fun put(body: RequestBody): Builder = method("PUT", body)
        fun post(body: RequestBody): Builder = method("POST", body)
        fun patch(body: RequestBody): Builder = method("PATCH", body)

        fun method(method: String, body: RequestBody?): Builder = apply {
            require(method.isNotEmpty() && method.all { it in '!'..'~' }) { "unexpected method: $method" }
            require(body == null || method != "GET" && method != "HEAD") { "method $method must not have a request body." }
            require(body != null || method !in setOf("POST", "PUT", "PATCH")) { "method $method must have a request body." }
            this.method = method
            this.body = body
        }

        fun build(): Request = Request(checkNotNull(url) { "url == null" }, method, Headers(headers.toList()), body, tags.toMap())
    }
}

/** [close] 只在还没读完时断开连接，读完的连接已经还回去了 */
class ResponseBody internal constructor(
    private val source: BufferedSource,
    private val length: Long,
    private val type: String?,
    private val release: () -> Unit = source::close
) : Closeable {
    internal constructor(bytes: ByteArray, length: Long, type: String?) : this(Buffer().write(bytes), length, type)

    fun contentLength(): Long = length
    fun contentType(): MediaType? = type?.let { with(MediaType) { it.toMediaTypeOrNull() } }
    fun source(): BufferedSource = source
    fun string(): String = use { source.readUtf8() }
    fun bytes(): ByteArray = use { source.readByteArray() }
    fun byteStream(): java.io.InputStream = source.inputStream()

    internal fun peek(byteCount: Long): ResponseBody {
        val ahead = source.peek()
        ahead.request(byteCount)
        val copy = Buffer().also { it.write(ahead.buffer, minOf(byteCount, ahead.buffer.size)) }
        return ResponseBody(copy, copy.size, type)
    }

    override fun close() = release()

    companion object {
        fun String.toResponseBody(contentType: MediaType? = null): ResponseBody =
            encodeToByteArray().toResponseBody(contentType)
        fun ByteArray.toResponseBody(contentType: MediaType? = null): ResponseBody = ResponseBody(this, size.toLong(), contentType?.toString())
        fun BufferedSource.asResponseBody(contentType: MediaType? = null, contentLength: Long = -1L): ResponseBody = ResponseBody(this, contentLength, contentType?.toString())
    }
}

class Response internal constructor(
    val request: Request,
    val code: Int,
    /** 走系统网络栈时没有这段文字 */
    val message: String,
    val headers: Headers,
    val body: ResponseBody
) : Closeable {
    val isSuccessful: Boolean get() = code in 200..299
    val isRedirect: Boolean get() = code in 300..303 || code == 307 || code == 308

    fun header(name: String): String? = headers[name]
    fun peekBody(byteCount: Long): ResponseBody = body.peek(byteCount)
    fun newBuilder(): Builder = Builder(this)
    override fun close() = body.close()

    class Builder internal constructor(response: Response?) {
        constructor() : this(null)

        private var request = response?.request
        private var code = response?.code ?: 200
        private var message = response?.message.orEmpty()
        private val headers = response?.headers?.pairs.orEmpty().toMutableList()
        private var body = response?.body
        fun request(request: Request): Builder = apply { this.request = request }
        fun protocol(@Suppress("UNUSED_PARAMETER") protocol: Protocol): Builder = this
        fun code(code: Int): Builder = apply { this.code = code }
        fun message(message: String): Builder = apply { this.message = message }

        fun header(name: String, value: String): Builder = apply {
            headers.removeAll { it.first.equals(name, ignoreCase = true) }
            headers += name to value
        }

        fun removeHeader(name: String): Builder = apply { headers.removeAll { it.first.equals(name, ignoreCase = true) } }
        fun body(body: ResponseBody): Builder = apply { this.body = body }
        fun build(): Response = Response(checkNotNull(request) { "request == null" }, code, message, Headers(headers.toList()), checkNotNull(body) { "body == null" })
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
