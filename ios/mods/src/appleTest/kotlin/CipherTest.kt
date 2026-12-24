import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.TestKeys
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import moe.ouom.neriplayer.mod.sandbox.ScriptTransforms

/** GCM、RSA 的补齐是自己拼的，用公开的标准向量和私钥核对 */
class CipherTest {
    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun gcm(key: String, iv: String, plain: String) =
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(bytes(key), "AES"), GCMParameterSpec(128, bytes(iv))) }.doFinal(bytes(plain))

    @Test
    fun gcmMatchesThePublishedVectors() {
        assertContentEquals(bytes("58e2fccefa7e3061367f1d57a4e7455a"), gcm("00".repeat(16), "00".repeat(12), ""))
        assertContentEquals(bytes("0388dace60b6a392f328c2b971b2fe78ab6e47d42cec13bdf53a67b21257bddf"), gcm("00".repeat(16), "00".repeat(12), "00".repeat(16)))
        val key = "feffe9928665731c6d6a8f9467308308"
        val plain = "d9313225f88406e5a55909c5aff5269a86a7a9531534f7da2e4c303d8a318a721c3c0c95956809532fcf0e2449a6b525b16aedf5aa0de657ba637b391aafd255"
        val sealed = "42831ec2217774244b7221b784d0d49ce3aa212f2c02a4e035c17e2329aca12e21d514b25466931c7d8f6a5aac84aa051ba30b396a0aac973d58e091473f5985"
        assertContentEquals(bytes(sealed + "4d5c2af327cd64a62cf35abd2ba6fab4"), gcm(key, "cafebabefacedbaddecaf888", plain))
    }

    @Test
    fun gcmAcceptsOtherIvLengths() {
        val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
        val data = ByteArray(1000) { (it * 7).toByte() }
        for (size in listOf(1, 8, 16, 33)) {
            val iv = GCMParameterSpec(128, ByteArray(size) { 0xff.toByte() })
            val sealed = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, iv) }.doFinal(data)
            assertContentEquals(data, Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, iv) }.doFinal(sealed))
        }
    }

    @Test
    fun theHolderOfThePrivateKeyCanReadEveryPadding() {
        val key = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair().public as java.security.interfaces.RSAPublicKey
        val pem = "-----BEGIN PUBLIC KEY-----\n${Base64.getEncoder().encodeToString(key.encoded)}\n-----END PUBLIC KEY-----"
        fun open(sealed: ByteArray): ByteArray = BigInteger(1, sealed).modPow(TestKeys.exponent, key.modulus).toByteArray().let { ByteArray(128 - it.size) + it }

        val plain = open(ScriptTransforms.apply("rsa.pkcs1", pem, "secret".encodeToByteArray(), null, null))
        assertContentEquals(byteArrayOf(0, 2), plain.copyOf(2))
        val end = (2 until plain.size).first { plain[it].toInt() == 0 }
        assertEquals("secret", plain.copyOfRange(end + 1, plain.size).decodeToString())

        val block = open(ScriptTransforms.apply("rsa.oaep", pem, "secret".encodeToByteArray(), null, null))
        assertEquals(0, block[0].toInt())
        with(Cipher) {
            val seed = block.copyOfRange(1, 21) xor mask(block.copyOfRange(21, 128), 20)
            val data = block.copyOfRange(21, 128) xor mask(seed, 107)
            assertContentEquals(java.security.MessageDigest.getInstance("SHA-1").digest(ByteArray(0)), data.copyOf(20))
            assertEquals("secret", data.copyOfRange(20, 107).dropWhile { it.toInt() == 0 }.drop(1).toByteArray().decodeToString())
        }
        assertFailsWith<GeneralSecurityException> { ScriptTransforms.apply("rsa.pkcs1", pem, ByteArray(118), null, null) }
    }
}
