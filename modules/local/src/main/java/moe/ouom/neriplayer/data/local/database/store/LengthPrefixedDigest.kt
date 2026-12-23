package moe.ouom.neriplayer.data.local.database.store

import java.security.MessageDigest

/**
 * 按「长度:内容|」逐个写入字段的 SHA-256。
 *
 * 大曲库一次要写几十万个很短的字段，每次都交给 [MessageDigest] 会有一次 JNI 调用；先攒进缓冲区再整块提交，
 * 摘要字节不变。长度按 UTF-16 计，已经落盘的摘要依赖这个格式，不能改。
 */
internal class LengthPrefixedDigest(bufferBytes: Int = DEFAULT_BUFFER_BYTES) {
    private val digest = MessageDigest.getInstance("SHA-256")
    private val buffer = ByteArray(maxOf(bufferBytes, MAX_PREFIX_BYTES))
    private var used = 0

    fun append(value: Any?) {
        val text = value?.toString() ?: NULL_TEXT
        putLength(text.length)
        if (!putAscii(text)) putBytes(text.toByteArray(Charsets.UTF_8))
        putByte(PIPE)
    }

    fun hex(): String {
        flush()
        return digest.digest().joinToString(separator = "") { byte ->
            HEX[(byte.toInt() shr 4) and 0xf].toString() + HEX[byte.toInt() and 0xf]
        }
    }

    private fun putLength(length: Int) {
        if (buffer.size - used < MAX_PREFIX_BYTES) flush()
        var divisor = 1
        while (length / divisor >= 10) divisor *= 10
        while (divisor > 0) {
            buffer[used++] = ('0'.code + length / divisor % 10).toByte()
            divisor /= 10
        }
        buffer[used++] = COLON
    }

    /** 纯 ASCII 且放得下时直接写进缓冲区；遇到其他字符时撤回，由调用方编码后再写 */
    private fun putAscii(text: String): Boolean {
        if (text.length > buffer.size - used) flush()
        if (text.length > buffer.size) return false
        val start = used
        for (char in text) {
            if (char.code >= ASCII_LIMIT) {
                used = start
                return false
            }
            buffer[used++] = char.code.toByte()
        }
        return true
    }

    private fun putBytes(bytes: ByteArray) {
        if (bytes.size > buffer.size - used) flush()
        if (bytes.size > buffer.size) {
            digest.update(bytes)
            return
        }
        bytes.copyInto(buffer, used)
        used += bytes.size
    }

    private fun putByte(byte: Byte) {
        if (used == buffer.size) flush()
        buffer[used++] = byte
    }

    private fun flush() {
        digest.update(buffer, 0, used)
        used = 0
    }

    private companion object {
        const val DEFAULT_BUFFER_BYTES = 16 * 1024
        const val MAX_PREFIX_BYTES = 11
        const val ASCII_LIMIT = 0x80
        const val NULL_TEXT = "<null>"
        const val HEX = "0123456789abcdef"
        const val COLON = ':'.code.toByte()
        const val PIPE = '|'.code.toByte()
    }
}
