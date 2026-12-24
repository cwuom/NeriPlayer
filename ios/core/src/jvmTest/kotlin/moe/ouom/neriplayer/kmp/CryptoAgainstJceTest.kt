package moe.ouom.neriplayer.kmp

import java.math.BigInteger
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import moe.ouom.neriplayer.kmp.crypto.Aes128
import moe.ouom.neriplayer.kmp.crypto.Md5
import moe.ouom.neriplayer.kmp.crypto.RawRsa
import moe.ouom.neriplayer.kmp.crypto.Sha256
import moe.ouom.neriplayer.kmp.crypto.hmacSha256Hex
import moe.ouom.neriplayer.kmp.crypto.toHex
import moe.ouom.neriplayer.kmp.netease.NeteaseCipher

/** 自己写的密码学实现逐个和系统实现对照，长度特意覆盖补位的边界 */
class CryptoAgainstJceTest {
    private val random = Random(20261223)
    private val lengths = (0..130) + listOf(255, 256, 1000, 4097)

    @Test
    fun digestsMatch() = lengths.forEach { length ->
        val data = random.nextBytes(length)
        assertContentEquals(MessageDigest.getInstance("MD5").digest(data), Md5.digest(data), "md5 $length")
        assertContentEquals(MessageDigest.getInstance("SHA-256").digest(data), Sha256.digest(data), "sha256 $length")
    }

    @Test
    fun hmacMatches() = listOf("k", "short key", "x".repeat(64), "y".repeat(100)).forEach { key ->
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key.toByteArray(), "HmacSHA256")) }
        assertEquals(mac.doFinal("消息 message".toByteArray()).toHex(), hmacSha256Hex(key, "消息 message"))
    }

    @Test
    fun aesMatches() = lengths.forEach { length ->
        val data = random.nextBytes(length)
        val key = random.nextBytes(16)
        val iv = random.nextBytes(16)
        val spec = SecretKeySpec(key, "AES")
        val ecb = Cipher.getInstance("AES/ECB/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, spec) }.doFinal(data)
        val cbc = Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, spec, IvParameterSpec(iv)) }.doFinal(data)
        assertContentEquals(ecb, Aes128.encryptEcb(data, key), "ecb $length")
        assertContentEquals(cbc, Aes128.encryptCbc(data, key, iv), "cbc $length")
    }

    @Test
    fun rsaMatches() = repeat(20) {
        val modulus = BigInteger(1024, java.util.Random(it.toLong())).setBit(1023).setBit(0)
        val bytes = modulus.toByteArray().let { raw -> raw.copyOfRange(raw.size - 128, raw.size) }
        val message = random.nextBytes(16)
        val expected = BigInteger(1, message).modPow(BigInteger.valueOf(65537), modulus).toString(16).padStart(256, '0')
        assertEquals(expected, RawRsa.encrypt(message, bytes).toHex())
    }

    @Test
    fun weapiCanBeOpenedWithTheSessionKey() {
        val sessionKey = "abcdefghij012345"
        val form = NeteaseCipher.weapi("""{"s":"测试"}""", sessionKey)
        val iv = IvParameterSpec("0102030405060708".toByteArray())
        fun open(data: ByteArray, key: String) = Cipher.getInstance("AES/CBC/PKCS5Padding")
            .apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key.toByteArray(), "AES"), iv) }.doFinal(data)
        val inner = open(java.util.Base64.getDecoder().decode(form.getValue("params")), sessionKey)
        assertEquals("""{"s":"测试"}""", open(java.util.Base64.getDecoder().decode(inner), "0CoJUm6Qyw8W8jud").decodeToString())
        assertEquals(256, form.getValue("encSecKey").length)
    }
}
