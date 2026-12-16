package moe.ouom.neriplayer.data.local.media.tags

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NeteaseClientSongKeyTest {
    @Test
    fun `song id is read from the client key whether it is a number or a string`() {
        assertEquals(1859245776L, neteaseSongIdFromClientKey(clientKey("""music:{"musicId":1859245776,"musicName":"Song"}""")))
        assertEquals(28285910L, neteaseSongIdFromClientKey(clientKey("""music:{"musicId":"28285910","format":"flac"}""")))
    }

    @Test
    fun `text around the key and line wrapped payloads are tolerated`() {
        val key = clientKey("""music:{"musicId":347230,"artist":[["Artist",5781]],"album":"A long enough album name"}""")
        val wrapped = key.chunked(40).joinToString("\n")

        assertEquals(347230L, neteaseSongIdFromClientKey("  $key  "))
        assertEquals(347230L, neteaseSongIdFromClientKey(wrapped))
    }

    @Test
    fun `podcast keys and anything that is not a client key are ignored`() {
        assertNull(neteaseSongIdFromClientKey(clientKey("""dj:{"programId":2064329279,"mainMusic":{"musicId":5}}""")))
        assertNull(neteaseSongIdFromClientKey(clientKey("""music:{"musicId":0}""")))
        assertNull(neteaseSongIdFromClientKey(clientKey("music:not json")))
        assertNull(neteaseSongIdFromClientKey("163 key(Don't modify):not base64 at all"))
        assertNull(neteaseSongIdFromClientKey("163 key(Don't modify):"))
        assertNull(neteaseSongIdFromClientKey("""{"stableKey":"1|netease|"}"""))
        assertNull(neteaseSongIdFromClientKey(null))
    }

    private fun clientKey(plain: String): String = "163 key(Don't modify):" + encrypt(plain)

    companion object {
        /** 与官方客户端一致：AES-128-ECB，密钥的十六进制为 2331346C6A6B5F215C5D2630553C2728 */
        fun encrypt(plain: String): String {
            val key = "2331346C6A6B5F215C5D2630553C2728".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
            return Base64.getEncoder().encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
        }
    }
}
