package moe.ouom.neriplayer.platform.netease.api.crypto

import java.io.IOException
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseAbroadCipherTest {

    @Test
    fun `decrypts a payload produced by the web settmusic algorithm`() {
        assertEquals(ABROAD_PLAIN, NeteaseAbroadCipher.decryptSearchResult(ABROAD_CIPHER))
        assertEquals(ABROAD_PLAIN, NeteaseAbroadCipher.decryptSearchResult(ABROAD_CIPHER.uppercase()))
    }

    @Test
    fun `decrypts the first blocks of the payload reported from an overseas network`() {
        // issue #796 里海外用户贴出的密文被截断，只核对完整的前两个分组
        val blocks = ISSUE_796_PREFIX.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

        val plain = NeteaseAbroadCipher.decryptBlocks(blocks, "fuck~#\$%^&*(458")
            .toString(StandardCharsets.UTF_8)

        assertTrue(plain, plain.startsWith("""{"searchQcReminder":null,"songs":[{"name":"City Blue","id":3457169400"""))
    }

    @Test
    fun `rejects malformed payloads instead of returning garbage`() {
        listOf(
            "",
            ABROAD_CIPHER.dropLast(1),
            ABROAD_CIPHER.dropLast(2),
            "zz" + ABROAD_CIPHER.drop(2),
            ABROAD_CIPHER.take(128)
        ).forEach { cipher ->
            assertThrows(cipher.take(16), IOException::class.java) {
                NeteaseAbroadCipher.decryptSearchResult(cipher)
            }
        }
    }

    @Test
    fun `wrong key fails the length or utf8 check`() {
        assertThrows(IOException::class.java) {
            NeteaseAbroadCipher.decrypt(ABROAD_CIPHER, "another-key")
        }
    }

    internal companion object {
        const val ABROAD_PLAIN =
            """{"songs":[{"name":"晴天","id":186001,"ar":[{"id":6452,"name":"周杰伦"}],"al":{"id":18905,""" +
                """"name":"叶惠美","picUrl":"https://p1.music.126.net/x.jpg"},"dt":269000}],"songCount":1}"""
        const val ABROAD_CIPHER =
            "35b1748964af8a7c1d883e3abf4d0338b10b0b6eead0f4a88695890d3b81b3e8427b50cbdeded4bb8a910d0a6735b1621" +
                "33bbaddffc4de3a3abf4d0338b10b0b4c056db9f7fcf4990489aae56e068a57b1c2743ba4f4383b7926ffdefb2daf1ea" +
                "8d898a6dc98120b813dc1e554c549bce281d345bff18bbf0d0906ed0921cb18f9ae52ebe88ec1d1903e1f6249f1dd9b16" +
                "8522d3128530633104aa18723bdbd2667265c3a39084eb4ecaa03d4704dd70890ed7514e3b0666c5adcc9bc3d335d7"
        const val ISSUE_796_PREFIX =
            "35b174dd82395f392e111c29b13b2f62648c0b4d553e6d3da095aa876fb649b10b6420a6f6a57e5f95dd0d2be8400824" +
                "4734aeec7cd4bbe0d60d0afda4f4526994a53035630acdd35e09c5dd89c2c3a00b99ebd521da66cfde86393a3b3b9ce8" +
                "edefe03a35ffd4e9a576d2ed174439076209c840eecf2f9c22c7ff58fdb1bc3a"
    }
}
