@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
@file:Suppress("PackageDirectoryMismatch")

package java.nio.charset

import moe.ouom.neriplayer.kmp.jdk.toByteArray
import moe.ouom.neriplayer.kmp.jdk.toNSData
import platform.CoreFoundation.CFStringConvertEncodingToNSStringEncoding
import platform.CoreFoundation.CFStringConvertIANACharSetNameToEncoding
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.kCFStringEncodingInvalidId
import platform.Foundation.CFBridgingRetain
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSString
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding

class UnsupportedCharsetException(name: String) : IllegalArgumentException(name)

class Charset private constructor(private val name: String) {
    fun name(): String = name
    override fun equals(other: Any?): Boolean = other is Charset && other.name == name
    override fun hashCode(): Int = name.hashCode()
    override fun toString(): String = name

    internal fun encode(text: String): ByteArray = when (this) {
        // 不成对的代理字符按 JDK 的规矩写成问号，两端算出来的哈希才一样
        UTF_8 -> (if (text.hasLoneSurrogate()) text.replaceLoneSurrogates() else text).encodeToByteArray()
        US_ASCII -> ByteArray(text.length) { index -> text[index].code.let { if (it < 0x80) it.toByte() else QUESTION } }
        ISO_8859_1 -> ByteArray(text.length) { index -> text[index].code.let { if (it < 0x100) it.toByte() else QUESTION } }
        // 编码里没有的字由系统换成相近的或问号
        else -> NSString.create(string = text).dataUsingEncoding(systemEncoding(name)!!, allowLossyConversion = true)?.toByteArray() ?: ByteArray(0)
    }

    internal fun decode(bytes: ByteArray, offset: Int, length: Int): String = when (this) {
        UTF_8 -> bytes.decodeToString(offset, offset + length)
        US_ASCII -> CharArray(length) { index -> bytes[offset + index].let { if (it >= 0) it.toInt().toChar() else '\uFFFD' } }.concatToString()
        ISO_8859_1 -> CharArray(length) { index -> (bytes[offset + index].toInt() and 0xff).toChar() }.concatToString()
        else -> NSString.create(data = bytes.copyOfRange(offset, offset + length).toNSData(), encoding = systemEncoding(name)!!)?.toString().orEmpty()
    }

    private fun String.hasLoneSurrogate(): Boolean {
        var index = 0
        while (index < length) {
            val char = this[index]
            if (char.isSurrogate()) {
                if (!char.isHighSurrogate() || index + 1 >= length || !this[index + 1].isLowSurrogate()) return true
                index++
            }
            index++
        }
        return false
    }

    private fun String.replaceLoneSurrogates(): String = buildString(length) {
        val text = this@replaceLoneSurrogates
        var index = 0
        while (index < text.length) {
            val char = text[index]
            if (char.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()) {
                append(char).append(text[++index])
            } else {
                append(if (char.isSurrogate()) '?' else char)
            }
            index++
        }
    }

    companion object {
        private const val QUESTION: Byte = 0x3F
        val UTF_8 = Charset("UTF-8")
        val US_ASCII = Charset("US-ASCII")
        val ISO_8859_1 = Charset("ISO-8859-1")

        /** 少数服务器用 GBK 之类的编码回目录列表，交给系统解 */
        fun forName(name: String): Charset = when (val upper = name.trim().uppercase()) {
            "UTF-8", "UTF8" -> UTF_8
            "US-ASCII", "ASCII" -> US_ASCII
            "ISO-8859-1", "LATIN1" -> ISO_8859_1
            else -> if (systemEncoding(upper) != null) Charset(upper) else throw UnsupportedCharsetException(name)
        }

        private fun systemEncoding(name: String): ULong? {
            val reference = CFBridgingRetain(name)
            @Suppress("UNCHECKED_CAST")
            val encoding = CFStringConvertIANACharSetNameToEncoding(reference as CFStringRef?)
            CFBridgingRelease(reference)
            return if (encoding == kCFStringEncodingInvalidId) null else CFStringConvertEncodingToNSStringEncoding(encoding)
        }
    }
}

object StandardCharsets {
    val UTF_8: Charset = Charset.UTF_8
    val US_ASCII: Charset = Charset.US_ASCII
    val ISO_8859_1: Charset = Charset.ISO_8859_1
}
