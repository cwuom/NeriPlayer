@file:Suppress("PackageDirectoryMismatch")

package java.net

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import platform.Foundation.NSURL
import platform.posix.AF_INET6
import platform.darwin.inet_pton

class URISyntaxException(input: String) : Exception("invalid uri: $input")

class UnknownHostException(message: String) : java.io.IOException(message)
class ConnectException(message: String) : SocketException(message)
class NoRouteToHostException(message: String) : SocketException(message)
class ProtocolException(message: String) : java.io.IOException(message)
class SocketTimeoutException(message: String = "") : java.io.InterruptedIOException(message)
open class SocketException(message: String) : java.io.IOException(message)

/** 只拆不改：各部分保持原样，[path] 额外做一次百分号解码 */
class URI(text: String) {
    val scheme: String?
    val rawAuthority: String?
    val rawPath: String
    val rawQuery: String?
    val rawFragment: String?

    init {
        if (text.any { it <= ' ' || it in "\"<>\\^`{|}" }) throw URISyntaxException(text)
        if (brokenEscape.containsMatchIn(text)) throw URISyntaxException(text)
        val match = pattern.matchEntire(text) ?: throw URISyntaxException(text)
        fun part(index: Int) = match.groups[index]?.value
        scheme = part(1)
        rawAuthority = part(2)?.ifEmpty { null }
        rawPath = part(3).orEmpty()
        rawQuery = part(4)
        rawFragment = part(5)
    }

    constructor(scheme: String, userInfo: String?, host: String, port: Int, path: String?, query: String?, fragment: String?) : this(
        buildString {
            append(scheme).append("://")
            userInfo?.let { append(it).append('@') }
            append(if (':' in host && !host.startsWith('[')) "[$host]" else host)
            if (port != -1) append(':').append(port)
            append(path.orEmpty())
            query?.let { append('?').append(it) }
            fragment?.let { append('#').append(it) }
        }
    )

    /** 路径是原文，不能直接放进网址的字符在这里转义 */
    constructor(scheme: String?, host: String?, path: String, fragment: String?) : this(
        buildString {
            scheme?.let { append(it).append(':') }
            host?.let { append("//").append(it) }
            append(escaped(path))
            fragment?.let { append('#').append(escaped(it)) }
        }
    )

    /** 不合规的主机名和 Java 一样当作没有 */
    val host: String? get() = rawAuthority?.substringAfterLast('@')
        ?.let { if (it.startsWith('[')) it.substringBefore(']') + "]" else it.substringBefore(':') }
        ?.takeIf { if (it.startsWith('[')) isIpv6(it.removeSurrounding("[", "]")) else hostName.matches(it) || ipv4.matches(it) }
    val rawUserInfo: String? get() = userInfo
    val userInfo: String? get() = rawAuthority?.takeIf { '@' in it }?.substringBeforeLast('@')
    val port: Int get() = rawAuthority?.substringAfterLast('@')?.substringAfterLast(']')?.substringAfter(':', "")?.toIntOrNull() ?: -1
    val path: String get() = if ('%' in rawPath) URLDecoder.decode(rawPath.replace("+", "%2B"), "UTF-8") else rawPath

    /** 只去掉路径里的 `.` 和 `..` */
    fun normalize(): URI {
        val parts = rawPath.split('/')
        if (parts.none { it == "." || it == ".." }) return this
        val kept = ArrayList<String>()
        for (part in parts) when {
            part == "." -> Unit
            part == ".." && kept.size > 1 -> kept.removeAt(kept.lastIndex)
            else -> kept += part
        }
        return URI("$scheme://${rawAuthority.orEmpty()}${kept.joinToString("/")}" + (rawQuery?.let { "?$it" } ?: "") + (rawFragment?.let { "#$it" } ?: ""))
    }

    /** 输入里本来就只有 ASCII，或者各部分已经转义过 */
    fun toASCIIString(): String = toString()

    override fun toString(): String = buildString {
        scheme?.let { append(it).append(':') }
        rawAuthority?.let { append("//").append(it) }
        append(rawPath)
        rawQuery?.let { append('?').append(it) }
        rawFragment?.let { append('#').append(it) }
    }

    private companion object {
        /** 有好几段时最后一段要以字母开头，只有一段的不要求，与 Java 相同 */
        val hostName = Regex("(?:(?:[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\\.)+[A-Za-z](?:[A-Za-z0-9-]*[A-Za-z0-9])?|[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)\\.?")
        val ipv4 = Regex("(?:(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)(?:\\.(?!$)|$)){4}")
        fun escaped(text: String): String = buildString {
            for (byte in text.encodeToByteArray()) {
                val code = byte.toInt() and 0xff
                val char = code.toChar()
                if (code < 128 && (char.isLetterOrDigit() || char in "_-!.~'()*/;:@&=+$,")) append(char)
                else append('%').append(code.toString(16).uppercase().padStart(2, '0'))
            }
        }
        val brokenEscape = Regex("%(?![0-9A-Fa-f]{2})")
        val pattern = Regex("(?:([A-Za-z][A-Za-z0-9+.-]*):)?(?://([^/?#]*))?([^?#]*)(?:\\?([^#]*))?(?:#(.*))?")
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun isIpv6(text: String): Boolean = memScoped { inet_pton(AF_INET6, text.substringBefore('%'), allocArray<UByteVar>(16)) == 1 }

/** 国际化域名转成 ASCII，编码交给系统 */
object IDN {
    const val USE_STD3_ASCII_RULES = 2

    fun toASCII(input: String, flag: Int): String {
        val labels = input.split('.', '。', '．', '｡')
        require(labels.dropLast(1).all { it.isNotEmpty() }) { "Empty label is not a legal name" }
        if (flag and USE_STD3_ASCII_RULES != 0) {
            require(input.all { it.code > 127 || it.isLetterOrDigit() || it == '-' || it == '.' }) { "Contains non-LDH ASCII characters" }
        }
        if (input.all { it.code < 128 }) return input
        return requireNotNull(NSURL.URLWithString("http://" + labels.joinToString("."))?.host?.takeIf { host -> host.all { it.code < 128 } }) { "invalid domain name: $input" }
    }
}

object URLEncoder {
    private const val HEX = "0123456789ABCDEF"

    fun encode(text: String, @Suppress("UNUSED_PARAMETER") charset: String): String = buildString {
        for (byte in text.encodeToByteArray()) {
            val code = byte.toInt() and 0xff
            val char = code.toChar()
            when {
                char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in ".-*_" -> append(char)
                char == ' ' -> append('+')
                else -> append('%').append(HEX[code ushr 4]).append(HEX[code and 15])
            }
        }
    }
}

object URLDecoder {
    fun decode(text: String, @Suppress("UNUSED_PARAMETER") charset: String): String {
        val output = java.io.ByteArrayOutputStream(text.length)
        var index = 0
        while (index < text.length) {
            when (val char = text[index]) {
                '%' -> {
                    val value = if (index + 2 < text.length) text.substring(index + 1, index + 3).toIntOrNull(16) else null
                    output.write(requireNotNull(value) { "invalid percent encoding" })
                    index += 3
                    continue
                }
                '+' -> output.write(' '.code)
                else -> {
                    val end = if (char.isHighSurrogate() && index + 1 < text.length) index + 2 else index + 1
                    output.write(text.substring(index, end).encodeToByteArray())
                    index = end
                    continue
                }
            }
            index++
        }
        return output.toByteArray().decodeToString()
    }
}
