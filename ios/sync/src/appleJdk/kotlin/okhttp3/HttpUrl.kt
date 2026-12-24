package okhttp3

import java.net.InetAddress
import java.net.URLDecoder
import platform.Foundation.NSURL

/** 解析、转义和拼接规则与 OkHttp 相同；只支持 http 和 https。IPv6 地址的 [host] 不带方括号 */
class HttpUrl private constructor(
    val scheme: String,
    private val credentials: String,
    val host: String,
    val port: Int,
    private val encodedSegments: List<String>,
    val encodedQuery: String?,
    private val encodedFragment: String?
) {
    val username: String get() = decode(credentials.removeSuffix("@").substringBefore(':'))
    val password: String get() = decode(credentials.removeSuffix("@").substringAfter(':', ""))
    val encodedPath: String get() = encodedSegments.joinToString("/", prefix = "/")
    val pathSegments: List<String> get() = encodedSegments.map(::decode)
    val pathSize: Int get() = encodedSegments.size
    val query: String? get() = encodedQuery?.let { URLDecoder.decode(it, "UTF-8") }
    fun queryParameter(name: String): String? = queryParameterValues(name).firstOrNull()

    fun queryParameterValues(name: String): List<String?> = encodedQuery?.split('&').orEmpty()
        .filter { URLDecoder.decode(it.substringBefore('='), "UTF-8") == name }.map { URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }

    val querySize: Int get() = encodedQuery?.split('&')?.size ?: 0
    val queryParameterNames: Set<String> get() = encodedQuery?.split('&')?.mapTo(LinkedHashSet()) { URLDecoder.decode(it.substringBefore('='), "UTF-8") }.orEmpty()
    val fragment: String? get() = encodedFragment?.let(::decode)
    val isHttps: Boolean get() = scheme == "https"

    fun newBuilder(): Builder = Builder(this)

    fun resolve(link: String): HttpUrl? = runCatching {
        val text = link.trim()
        when {
            absolute.containsMatchIn(text) -> parse(text)
            text.startsWith("//") -> parse("$scheme:$text")
            else -> {
                val (path, query, fragment) = split(text)
                val base = when {
                    path.startsWith("/") -> canonicalPath(path.drop(1))
                    path.isEmpty() -> encodedSegments
                    else -> canonicalPath((encodedSegments.dropLast(1) + path).joinToString("/"))
                }
                HttpUrl(scheme, credentials, host, port, base, query ?: encodedQuery.takeIf { path.isEmpty() }, fragment)
            }
        }
    }.getOrNull()

    override fun toString(): String = buildString {
        append(scheme).append("://").append(credentials).append(if (':' in host) "[$host]" else host)
        if (port != defaultPort(scheme)) append(':').append(port)
        append(encodedPath)
        if (encodedQuery != null) append('?').append(encodedQuery)
        if (encodedFragment != null) append('#').append(encodedFragment)
    }

    override fun equals(other: Any?): Boolean = other is HttpUrl && other.toString() == toString()
    override fun hashCode(): Int = toString().hashCode()

    class Builder internal constructor(url: HttpUrl) {
        constructor() : this(HttpUrl("http", "", "", defaultPort("http"), listOf(""), null, null))

        private var scheme = url.scheme
        private var credentials = url.credentials
        private var host = url.host
        /** 没写明端口的地址，换协议时端口跟着换 */
        private var port = url.port.takeIf { it != defaultPort(url.scheme) }
        private val segments = url.encodedSegments.toMutableList()
        private var query = url.encodedQuery
        private var fragment = url.encodedFragment

        fun scheme(value: String): Builder = apply {
            scheme = value.lowercase()
            require(scheme == "http" || scheme == "https") { "unexpected scheme: $value" }
        }

        fun host(value: String): Builder = apply { host = value }

        fun port(value: Int): Builder = apply {
            require(value in 1..65535) { "unexpected port: $value" }
            port = value
        }

        fun username(value: String): Builder = apply { credentials = credentials(encode(value, USER_SET), credentials.removeSuffix("@").substringAfter(':', "")) }
        fun password(value: String): Builder = apply { credentials = credentials(credentials.removeSuffix("@").substringBefore(':'), encode(value, USER_SET)) }
        private fun credentials(name: String, password: String) = if (name.isEmpty() && password.isEmpty()) "" else name + (if (password.isEmpty()) "" else ":$password") + "@"

        fun addPathSegment(segment: String): Builder = apply {
            when (segment) {
                "." -> if (segments.last().isNotEmpty()) segments += ""
                ".." -> if (segments.size > 1) segments[segments.lastIndex - 1] = "".also { segments.removeAt(segments.lastIndex) } else segments[0] = ""
                else -> encode(segment, PATH_SET).let { if (segments.last().isEmpty()) segments[segments.lastIndex] = it else segments += it }
            }
        }

        fun addPathSegments(path: String): Builder = apply { path.split('/', '\\').forEach(::addPathSegment) }

        fun setPathSegment(index: Int, segment: String): Builder = apply {
            require(segment != "." && segment != "..") { "unexpected path segment: $segment" }
            segments[index] = encode(segment, PATH_SET)
        }

        fun removePathSegment(index: Int): Builder = apply {
            segments.removeAt(index)
            if (segments.isEmpty()) segments += ""
        }

        fun addQueryParameter(name: String, value: String?): Builder = apply {
            val pair = encode(name, QUERY_SET) + (value?.let { "=" + encode(it, QUERY_SET) } ?: "")
            query = query?.let { "$it&$pair" } ?: pair
        }

        /** 同名参数全部换成这一个，放在末尾 */
        fun setQueryParameter(name: String, value: String?): Builder = apply {
            query = query?.split('&')?.filterNot { URLDecoder.decode(it.substringBefore('='), "UTF-8") == name }?.joinToString("&")?.ifEmpty { null }
            addQueryParameter(name, value)
        }

        fun fragment(value: String?): Builder = apply { fragment = value?.let { encode(it, "") } }
        fun query(value: String?): Builder = apply { query = value?.let { encode(it, " \"'<>#") } }
        fun encodedPath(path: String): Builder = apply {
            require(path.startsWith("/")) { "unexpected encodedPath: $path" }
            segments.clear()
            segments += canonicalPath(path.drop(1))
        }

        fun build(): HttpUrl = HttpUrl(scheme, credentials, host.ifEmpty { throw IllegalStateException("host == null") }, port ?: defaultPort(scheme), segments.toList(), query, fragment)
    }

    companion object {
        private const val PATH_SET = " \"<>^`{}|/\\?#"
        private const val QUERY_SET = " !\"#$&'(),/:;<=>?@[]\\^`{|}~"
        private const val USER_SET = " \"':;<=>@[]^`{}|/\\?#"
        private const val HEX = "0123456789ABCDEF"
        private val absolute = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
        private val authority = Regex("^(https?):[/\\\\]*([^/\\\\?#]*)(.*)$", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

        fun String.toHttpUrl(): HttpUrl = parse(this)
        fun String.toHttpUrlOrNull(): HttpUrl? = runCatching { parse(this) }.getOrNull()

        fun defaultPort(scheme: String): Int = if (scheme == "https") 443 else 80

        private fun parse(text: String): HttpUrl {
            val match = requireNotNull(authority.matchEntire(text.trim())) { "Expected URL scheme 'http' or 'https'" }
            val scheme = match.groupValues[1].lowercase()
            val server = match.groupValues[2]
            val credentials = server.substringBeforeLast('@', "").let { if (it.isEmpty()) "" else "$it@" }
            val address = server.substringAfterLast('@')
            val portText = address.substringAfterLast(']').substringAfter(':', "")
            val host = canonicalHost(address.removeSuffix(if (portText.isEmpty()) "" else ":$portText").removeSuffix(":"))
            val port = if (portText.isEmpty()) defaultPort(scheme) else requireNotNull(portText.toIntOrNull()?.takeIf { it in 1..65535 }) { "Invalid URL port: \"$portText\"" }
            val (path, query, fragment) = split(match.groupValues[3])
            return HttpUrl(scheme, credentials, host, port, canonicalPath(path.drop(1)), query, fragment)
        }

        /** IPv6 换成统一写法，中文域名换成 punycode，同一台服务器只有一种写法 */
        private fun canonicalHost(raw: String): String {
            if (raw.startsWith("[") && raw.endsWith("]")) return shortest(InetAddress.getByName(raw).hostAddress)
            val host = if (raw.all { it.code < 0x80 }) raw.lowercase() else NSURL.URLWithString("http://$raw/")?.host.orEmpty().lowercase()
            require(host.isNotEmpty() && host.all { it in '!'..'~' && it !in "\"<>\\^`{|}%[]:@" }) { "Invalid URL host: \"$raw\"" }
            return host
        }

        /** 最长的一串零缩写成 `::` */
        private fun shortest(address: String): String {
            val run = Regex("(?:^|:)0(?::0)+(?=:|$)").findAll(address).maxByOrNull { it.value.count { char -> char == '0' } } ?: return address
            return address.substring(0, run.range.first) + "::" + address.substring(run.range.last + 1).removePrefix(":")
        }

        private fun split(text: String): Triple<String, String?, String?> {
            val body = text.substringBefore('#')
            return Triple(
                body.substringBefore('?'),
                if ('?' in body) encode(body.substringAfter('?'), " \"'<>#", keepsEscapes = true) else null,
                if ('#' in text) encode(text.substringAfter('#'), "", keepsEscapes = true) else null
            )
        }

        private fun canonicalPath(path: String): List<String> {
            val result = mutableListOf<String>()
            val parts = path.replace('\\', '/').split('/')
            for ((index, part) in parts.withIndex()) {
                val last = index == parts.lastIndex
                when (part.lowercase().replace("%2e", ".")) {
                    "." -> if (last) result += ""
                    ".." -> { result.removeLastOrNull(); if (last) result += "" }
                    else -> result += encode(part, PATH_SET, keepsEscapes = true)
                }
            }
            return result.ifEmpty { listOf("") }
        }

        private fun decode(text: String): String = if ('%' in text) runCatching { URLDecoder.decode(text.replace("+", "%2B"), "UTF-8") }.getOrDefault(text) else text

        private fun encode(text: String, reserved: String, keepsEscapes: Boolean = false): String {
            if (text.all { it in '!'..'~' && it !in reserved && it != '%' }) return text
            val bytes = text.encodeToByteArray()
            return buildString(text.length + 16) {
                for ((index, byte) in bytes.withIndex()) {
                    val code = byte.toInt() and 0xff
                    val escaped = code == '%'.code && keepsEscapes && isEscape(bytes, index)
                    if (escaped || (code in 0x21..0x7e && code.toChar() !in reserved && code != '%'.code)) append(code.toChar())
                    else append('%').append(HEX[code ushr 4]).append(HEX[code and 15])
                }
            }
        }

        private fun isEscape(bytes: ByteArray, index: Int): Boolean =
            index + 2 < bytes.size && bytes[index + 1].toInt().toChar().digitToIntOrNull(16) != null && bytes[index + 2].toInt().toChar().digitToIntOrNull(16) != null
    }
}
