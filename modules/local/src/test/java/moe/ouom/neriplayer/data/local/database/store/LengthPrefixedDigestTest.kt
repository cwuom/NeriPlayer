package moe.ouom.neriplayer.data.local.database.store

import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class LengthPrefixedDigestTest {

    @Test
    fun `buffering does not change the stored digest format`() {
        val values = listOf<Any?>(
            0, 9, 10, 99, 100, -1, Long.MIN_VALUE, Long.MAX_VALUE, true, null, "", "|", "12:34|",
            "晴天", "ひらがな", "🎵 emoji", "\uD83C 半个代理对", "é", "x".repeat(64), "歌".repeat(300), "a".repeat(5_000)
        )

        listOf(1, 16, 64, 1024, 16 * 1024).forEach { bufferBytes ->
            assertEquals("buffer=$bufferBytes", reference(values), digest(values, bufferBytes))
        }
    }

    @Test
    fun `random fields match the unbuffered digest at every buffer boundary`() {
        val random = Random(7)
        val alphabet = "abc019:|<>-_ 周杰伦夜曲ぁé🎵"
        val values = List(2_000) { String(CharArray(random.nextInt(40)) { alphabet[random.nextInt(alphabet.length)] }) }

        (11..80 step 3).forEach { bufferBytes ->
            assertEquals("buffer=$bufferBytes", reference(values), digest(values, bufferBytes))
        }
    }

    private fun digest(values: List<Any?>, bufferBytes: Int): String =
        LengthPrefixedDigest(bufferBytes).apply { values.forEach(::append) }.hex()

    private fun reference(values: List<Any?>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        values.forEach { value ->
            val text = value?.toString() ?: "<null>"
            digest.update("${text.length}:".toByteArray(Charsets.UTF_8))
            digest.update(text.toByteArray(Charsets.UTF_8))
            digest.update("|".toByteArray(Charsets.UTF_8))
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
