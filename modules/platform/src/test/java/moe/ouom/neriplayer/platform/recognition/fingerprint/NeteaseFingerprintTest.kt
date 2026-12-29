package moe.ouom.neriplayer.platform.recognition.fingerprint

import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.InflaterInputStream
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 期望值来自网易云网页组件对同一段声音算出的结果，逐字节一致才和曲库里的指纹是同一套 */
class NeteaseFingerprintTest {

    @Test
    fun `noise gives the same fingerprint as the original component`() {
        assertEquals(
            "9180ade8ae74717e0c20a36af76112eb210478cca0dcc3eceb48ac2b6b1f1984",
            sha256(opened(NeteaseFingerprint.of(noise(8_000 * 6))))
        )
    }

    @Test
    fun `a square wave with many equal peaks gives the same fingerprint`() {
        val wave = FloatArray(8_000 * 6) { if ((it / 40) % 2 == 0) 0.5f else -0.5f }

        assertEquals(
            "9d326e315f6a88c62fcbf332138a2ca5f9459a64379ec83ed366a918eb8f16f0",
            sha256(opened(NeteaseFingerprint.of(wave)))
        )
    }

    @Test
    fun `picked samples of a faster recording give the same fingerprint`() {
        val recording = noise(48_000 * 8)
        val picked = FloatArray(8_000 * 6) { recording[48_000 + it * 6] }

        assertEquals(
            "78ce87c23e2b0471ac8ec44152283692406d3c873726e65c630e572170f2ffa0",
            sha256(opened(NeteaseFingerprint.of(picked)))
        )
    }

    @Test
    fun `a sine wave matches the packet the original component sent`() {
        val wave = FloatArray(8_000 * 6) { (sin(it * 6 * 0.01) * 0.5).toFloat() }

        assertArrayEquals(opened(Base64.getDecoder().decode(ORIGINAL_SINE_PACKET)), opened(NeteaseFingerprint.of(wave)))
    }

    @Test
    fun `the packet carries the real length of the sound`() {
        val plain = ByteBuffer.wrap(opened(NeteaseFingerprint.of(noise(8_000 * 3)))).order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(3f, plain.getFloat(35), 0f)
    }

    @Test
    fun `sound shorter than one frame has no peaks`() {
        assertTrue(findSpectrumPeaks(FloatArray(2_047) { 0.3f }).isEmpty())
        assertEquals(79, opened(NeteaseFingerprint.of(FloatArray(100))).size)
    }

    @Test
    fun `silence has no peaks`() {
        assertTrue(findSpectrumPeaks(FloatArray(8_000 * 3)).isEmpty())
    }

    @Test
    fun `the transform only accepts powers of two`() {
        assertThrows(IllegalArgumentException::class.java) { RealFft(1_000) }
        assertThrows(IllegalArgumentException::class.java) { RealFft(1) }
    }

    @Test
    fun `a constant input only has energy in the first bin`() {
        val power = FloatArray(5)
        RealFft(8).powerSpectrum(FloatArray(8) { 1f }, power)

        assertArrayEquals(floatArrayOf(64f, 0f, 0f, 0f, 0f), power, 0f)
    }

    private fun noise(size: Int): FloatArray {
        var state = 0x9e3779b9.toInt()
        return FloatArray(size) {
            state = state * 1_664_525 + 1_013_904_223
            state.toFloat() / 2_147_483_648f * 0.75f
        }
    }

    private fun opened(packet: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec("4B97221F27F02907".toByteArray(), "AES"))
        return InflaterInputStream(ByteArrayInputStream(cipher.doFinal(packet))).use { it.readBytes() }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val ORIGINAL_SINE_PACKET = "uLsYcabnjbmgFsxqyv/mkSfnvs84rKhuzILZ1sIWCKHKUBINuqGfMpBzluCcEaP+IfFLrF3CrcTr63Vu" +
            "TDJszpBWBgk/cw9OaraFMaWs9/8Q95ITS5FZ0TiE1mnW37LQlhF2I/xdvfVYHutPXWBEFPR9CXUyAixr3ormVQJLc/ZH8/e4CJnDOQh3" +
            "pvDg73XDiViMxPCxxzsZJf81pM8rkQ=="
    }
}
