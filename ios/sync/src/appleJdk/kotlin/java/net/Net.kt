@file:Suppress("PackageDirectoryMismatch")

package java.net

class URISyntaxException(input: String) : Exception("invalid uri: $input")

class UnknownHostException(message: String) : java.io.IOException(message)
class ConnectException(message: String) : java.io.IOException(message)
class SocketTimeoutException(message: String) : java.io.IOException(message)
open class SocketException(message: String) : java.io.IOException(message)

/** 只分得清“跟着系统设置走”和“不走代理” */
class Proxy private constructor() {
    companion object {
        val NO_PROXY = Proxy()
    }
}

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

    val host: String? get() = rawAuthority?.substringAfterLast('@')?.let { if (it.startsWith('[')) it.substringBefore(']') + "]" else it.substringBefore(':') }?.ifEmpty { null }
    val rawUserInfo: String? get() = rawAuthority?.takeIf { '@' in it }?.substringBeforeLast('@')
    val userInfo: String? get() = rawUserInfo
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

    private companion object {
        val brokenEscape = Regex("%(?![0-9A-Fa-f]{2})")
        val pattern = Regex("(?:([A-Za-z][A-Za-z0-9+.-]*):)?(?://([^/?#]*))?([^?#]*)(?:\\?([^#]*))?(?:#(.*))?")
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
