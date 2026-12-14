package moe.ouom.neriplayer.platform.netease.api.crypto

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 样本由独立的 Python 实现生成：ChaCha20 用 cryptography 库，Zstd 帧用 zstandard 库解压确认。
 */
class NeteaseClientLogCipherTest {
    private val entropyKey = ByteArray(32) { (0xB0 + it).toByte() }
    private val entropyUuid = ByteArray(16) { (0x10 + it).toByte() }
    private val meta = """{"MUSIC_U":"token","os":"pc"}""".toByteArray()

    @Test
    fun `chacha20 matches the RFC 8439 encryption example`() {
        val plaintext = ("Ladies and Gentlemen of the class of '99: If I could offer you only one tip " +
            "for the future, sunscreen would be it.").toByteArray()
        val cipher = NeteaseClientLogCipher.chacha20(
            key = ByteArray(32) { it.toByte() },
            counter = 1,
            nonce = hex("000000000000004a00000000"),
            input = plaintext
        )

        assertEquals(
            "6e2e359a2568f98041ba0728dd0d6981e97e7aec1d4360c20a27afccfd9fae0bf91b65c5524733ab8f593dabcd62b357" +
                "1639d624e65152ab8f530c359f0861d807ca0dbf500d6a6156a38e088a22b65e52bc514d16ccf806818ce91ab7793736" +
                "5af90bbf74a35be6b40b8eedf2785e42874d",
            cipher.toHex()
        )
    }

    @Test
    fun `small log matches the independent reference byte for byte`() {
        val body = "1700000000\u0001_plv\u0001{\"id\":\"186016\"}".toByteArray()

        val encoded = NeteaseClientLogCipher.encode(meta, body, NeteaseClientLogEntropy(entropyKey, entropyUuid, 0x1234))

        assertEquals(
            "4e43424c030000006700101112131415161718191a1b1c1d1e1f8238dfd506a64b25dc872decedbb447490dce212e2ef" +
                "46ebb6c04ee5d3ba1fa634120000341200003100000043431d004368db6703e23931643487b5fb8b956d298eec593ab0" +
                "8242d0de76b3942b00341200006ee8edbc902a0296698d9f4bbc210ac9dcc279070781ad55a42ff615569d34858a5e00" +
                "a91e916173adb484",
            encoded.toHex()
        )
    }

    @Test
    fun `body larger than one frame is split and sequenced like the reference`() {
        val body = ByteArray(0x8000 + 100) { ((it * 7) and 0xff).toByte() }

        val encoded = NeteaseClientLogCipher.encode(meta, body, NeteaseClientLogEntropy(entropyKey, entropyUuid, 0xffff))

        assertEquals(32995, encoded.size)
        val header = ByteBuffer.wrap(encoded).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0xffff, header.getInt(58))
        assertEquals(0x10000, header.getInt(62))
        assertEquals(
            "26e4235856ab3ffbe2100b0307b592461f73ddfc8befe98757dce039562467da",
            MessageDigest.getInstance("SHA-256").digest(encoded).toHex()
        )
    }

    @Test
    fun `key wrap clamps the leading byte below the modulus`() {
        val clamped = entropyKey.copyOf().also { it[0] = 0xA2.toByte() }

        assertEquals(
            "8238dfd506a64b25dc872decedbb447490dce212e2ef46ebb6c04ee5d3ba1fa6",
            NeteaseClientLogCipher.wrapKey(clamped).toHex()
        )
    }

    @Test
    fun `empty body still produces a valid zstd frame with one last raw block`() {
        assertEquals("28b52ffda000000000010000", NeteaseClientLogCipher.zstdRawFrame(ByteArray(0)).toHex())
    }

    @Test
    fun `zstd raw frame splits at the 128 KiB block limit`() {
        val input = ByteArray(128 * 1024 + 1) { it.toByte() }

        val frame = NeteaseClientLogCipher.zstdRawFrame(input)

        assertEquals(9 + 3 + 128 * 1024 + 3 + 1, frame.size)
        // 第一块不是最后一块：Last_Block 位为 0，大小为 128 KiB
        assertEquals((128 * 1024) shl 3, readUInt24(frame, 9))
        assertEquals(1 or (1 shl 3), readUInt24(frame, 9 + 3 + 128 * 1024))
        assertArrayEquals(byteArrayOf(input.last()), frame.copyOfRange(frame.size - 1, frame.size))
    }

    @Test
    fun `random entropy sets uuid version and variant bits`() {
        val entropy = NeteaseClientLogEntropy.random()

        assertEquals(0x40, entropy.uuid[6].toInt() and 0xf0)
        assertEquals(0x80, entropy.uuid[8].toInt() and 0xc0)
    }

    private fun readUInt24(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8) or
            ((bytes[offset + 2].toInt() and 0xff) shl 16)

    private fun hex(value: String): ByteArray = ByteArray(value.length / 2) { value.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
