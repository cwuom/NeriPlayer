@file:Suppress("PackageDirectoryMismatch")

package android.net

import java.net.URLDecoder

/** 只拼接和取参数，转义规则与安卓相同 */
class Uri private constructor(private val text: String) {
    fun getQueryParameter(name: String): String? {
        val query = text.substringBefore('#').substringAfter('?', "")
        return query.split('&').firstOrNull { decode(it.substringBefore('=')) == name }?.let { decode(it.substringAfter('=', "")) }
    }

    override fun toString(): String = text
    override fun equals(other: Any?): Boolean = other is Uri && other.text == text
    override fun hashCode(): Int = text.hashCode()

    class Builder {
        private var scheme = ""
        private var authority = ""
        private val path = StringBuilder()
        private val query = ArrayList<String>()

        fun scheme(value: String): Builder = apply { scheme = value }
        fun authority(value: String): Builder = apply { authority = encode(value) }
        fun appendPath(segment: String): Builder = apply { path.append('/').append(encode(segment)) }
        fun appendQueryParameter(name: String, value: String): Builder = apply { query += "${encode(name)}=${encode(value)}" }
        fun build(): Uri = Uri("$scheme://$authority$path" + if (query.isEmpty()) "" else query.joinToString("&", prefix = "?"))
    }

    companion object {
        private const val HEX = "0123456789ABCDEF"

        fun parse(text: String): Uri = Uri(text)

        fun encode(text: String): String = buildString {
            for (byte in text.encodeToByteArray()) {
                val code = byte.toInt() and 0xff
                val char = code.toChar()
                if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "_-!.~'()*") append(char)
                else append('%').append(HEX[code ushr 4]).append(HEX[code and 15])
            }
        }

        private fun decode(text: String): String = runCatching { URLDecoder.decode(text, "UTF-8") }.getOrDefault(text)
    }
}
