@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch")

package javax.crypto

import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.Key
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import javax.crypto.spec.AlgorithmParameterSpec
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.refTo
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreCrypto.CCCryptorCreateWithMode
import platform.CoreCrypto.CCCryptorRefVar
import platform.CoreCrypto.CCCryptorRelease
import platform.CoreCrypto.CCCryptorUpdate
import platform.CoreCrypto.CCHmac
import platform.CoreCrypto.kCCAlgorithmAES
import platform.CoreCrypto.kCCDecrypt
import platform.CoreCrypto.kCCEncrypt
import platform.CoreCrypto.kCCHmacAlgMD5
import platform.CoreCrypto.kCCHmacAlgSHA1
import platform.CoreCrypto.kCCHmacAlgSHA256
import platform.CoreCrypto.kCCHmacAlgSHA512
import platform.CoreCrypto.kCCModeCBC
import platform.CoreCrypto.kCCModeCTR
import platform.CoreCrypto.kCCModeECB
import platform.CoreCrypto.kCCModeOptionCTR_BE
import platform.CoreCrypto.kCCSuccess
import platform.posix.size_tVar

class BadPaddingException(message: String) : GeneralSecurityException(message)

private const val BLOCK = 16

class Mac private constructor(private val algorithm: UInt, private val size: Int) {
    private var key = ByteArray(0)

    fun init(key: SecretKeySpec) { this.key = key.encoded }

    fun doFinal(data: ByteArray): ByteArray = ByteArray(size).also { out ->
        CCHmac(algorithm, key.padded().refTo(0), key.size.convert(), data.padded().refTo(0), data.size.convert(), out.refTo(0))
    }

    companion object {
        fun getInstance(name: String): Mac = when (name) {
            "HmacMD5" -> Mac(kCCHmacAlgMD5, 16)
            "HmacSHA1" -> Mac(kCCHmacAlgSHA1, 20)
            "HmacSHA256" -> Mac(kCCHmacAlgSHA256, 32)
            "HmacSHA512" -> Mac(kCCHmacAlgSHA512, 64)
            else -> throw java.security.NoSuchAlgorithmException(name)
        }
    }
}

/** 空数组也要有地址可取 */
private fun ByteArray.padded(): ByteArray = if (isEmpty()) ByteArray(1) else this

/** 只支持模组接口用得到的那几种 AES，和 RSA 公钥加密 */
class Cipher private constructor(private val transformation: String) {
    private var encrypts = true
    private var key: Key? = null
    private var parameters: AlgorithmParameterSpec? = null

    fun init(mode: Int, key: Key, parameters: AlgorithmParameterSpec? = null) {
        encrypts = mode == ENCRYPT_MODE
        this.key = key
        this.parameters = parameters
    }

    fun doFinal(data: ByteArray): ByteArray {
        val key = checkNotNull(key) { "cipher is not initialized" }
        if (transformation.startsWith("RSA")) return rsa(key as? RSAPublicKey ?: throw InvalidKeyException("a public key is needed"), data)
        val secret = (key as? SecretKeySpec)?.encoded ?: throw InvalidKeyException("a secret key is needed")
        if (secret.size !in setOf(16, 24, 32)) throw InvalidKeyException("Invalid AES key length: ${secret.size} bytes")
        return when (transformation.split('/')[1]) {
            "ECB" -> blocks(kCCModeECB, secret, null, data)
            "CBC" -> blocks(kCCModeCBC, secret, iv(), data)
            "CTR" -> crypt(kCCModeCTR, true, secret, iv(), data)
            else -> Gcm(secret, (parameters as GCMParameterSpec)).run { if (encrypts) seal(data) else open(data) }
        }
    }

    private fun iv(): ByteArray = (parameters as IvParameterSpec).iv.also {
        if (it.size != BLOCK) throw GeneralSecurityException("Wrong IV length: must be 16 bytes long")
    }

    /** 补齐自己来做：系统解密时不检查补齐的内容对不对 */
    private fun blocks(mode: UInt, key: ByteArray, iv: ByteArray?, data: ByteArray): ByteArray {
        if (encrypts) {
            val extra = BLOCK - data.size % BLOCK
            return crypt(mode, true, key, iv, data + ByteArray(extra) { extra.toByte() })
        }
        if (data.isEmpty()) return data
        if (data.size % BLOCK != 0) throw GeneralSecurityException("Input length must be multiple of 16 when decrypting with padded cipher")
        val plain = crypt(mode, false, key, iv, data)
        val extra = plain.last().toInt()
        if (extra !in 1..BLOCK || (plain.size - extra until plain.size).any { plain[it].toInt() != extra }) {
            throw BadPaddingException("Given final block not properly padded")
        }
        return plain.copyOf(plain.size - extra)
    }

    private fun rsa(key: RSAPublicKey, data: ByteArray): ByteArray {
        val size = (key.modulus.bitLength() + 7) / 8
        val message = if ("OAEP" in transformation) oaep(data, size) else pkcs1(data, size)
        val sealed = BigInteger(1, message).modPow(key.publicExponent, key.modulus).toByteArray()
        return ByteArray(size).also { out -> minOf(sealed.size, size).let { sealed.copyInto(out, size - it, sealed.size - it) } }
    }

    private fun pkcs1(data: ByteArray, size: Int): ByteArray {
        if (data.size > size - 11) throw GeneralSecurityException("Data must not be longer than ${size - 11} bytes")
        val filler = ByteArray(size - data.size - 3).also { bytes ->
            random.nextBytes(bytes)
            for (index in bytes.indices) while (bytes[index].toInt() == 0) bytes[index] = random.nextInt(256).toByte()
        }
        return byteArrayOf(0, 2) + filler + byteArrayOf(0) + data
    }

    private fun oaep(data: ByteArray, size: Int): ByteArray {
        val hash = 20
        if (data.size > size - 2 * hash - 2) throw GeneralSecurityException("Data must not be longer than ${size - 2 * hash - 2} bytes")
        val block = sha1(ByteArray(0)) + ByteArray(size - data.size - 2 * hash - 2) + byteArrayOf(1) + data
        val seed = ByteArray(hash).also(random::nextBytes)
        val masked = block xor mask(seed, block.size)
        return byteArrayOf(0) + (seed xor mask(masked, hash)) + masked
    }

    companion object {
        const val ENCRYPT_MODE = 1
        const val DECRYPT_MODE = 2
        private val random = SecureRandom()

        fun getInstance(transformation: String): Cipher = Cipher(transformation)

        private fun sha1(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(data)

        internal fun mask(seed: ByteArray, size: Int): ByteArray {
            var out = ByteArray(0)
            var counter = 0
            while (out.size < size) out += sha1(seed + ByteArray(4) { (counter ushr (24 - 8 * it)).toByte() }).also { counter++ }
            return out.copyOf(size)
        }

        internal infix fun ByteArray.xor(other: ByteArray): ByteArray = ByteArray(size) { (this[it].toInt() xor other[it].toInt()).toByte() }

        internal fun crypt(mode: UInt, encrypts: Boolean, key: ByteArray, iv: ByteArray?, data: ByteArray): ByteArray = memScoped {
            if (data.isEmpty()) return data
            val cryptor = alloc<CCCryptorRefVar>()
            val status = CCCryptorCreateWithMode(
                if (encrypts) kCCEncrypt else kCCDecrypt, mode, kCCAlgorithmAES, 0u, iv?.refTo(0), key.refTo(0), key.size.convert(),
                null, 0u, 0, if (mode == kCCModeCTR) kCCModeOptionCTR_BE else 0u, cryptor.ptr
            )
            if (status != kCCSuccess) throw GeneralSecurityException("cipher error $status")
            val out = ByteArray(data.size)
            val moved = alloc<size_tVar>()
            val result = data.usePinned { source ->
                out.usePinned { target -> CCCryptorUpdate(cryptor.value, source.addressOf(0), data.size.convert(), target.addressOf(0), out.size.convert(), moved.ptr) }
            }
            CCCryptorRelease(cryptor.value)
            if (result != kCCSuccess || moved.value.toInt() != data.size) throw GeneralSecurityException("cipher error $result")
            out
        }
    }
}

/** 系统没有公开 C 的 GCM 接口，用计数器模式加上 GHASH 拼出来 */
private class Gcm(private val key: ByteArray, parameters: GCMParameterSpec) {
    private val tagBytes = parameters.tLen / 8
    private val table = table(Cipher.crypt(kCCModeECB, true, key, null, ByteArray(BLOCK)))
    private val counter = parameters.iv.let { iv ->
        if (iv.isEmpty()) throw GeneralSecurityException("IV must not be empty")
        if (iv.size == 12) iv + byteArrayOf(0, 0, 0, 1) else hash(iv)
    }

    fun seal(data: ByteArray): ByteArray = Cipher.crypt(kCCModeCTR, true, key, following(counter), data).let { it + tag(it) }

    fun open(sealed: ByteArray): ByteArray {
        if (sealed.size < tagBytes) throw BadPaddingException("Input too short - need tag")
        val body = sealed.copyOf(sealed.size - tagBytes)
        val wrong = tag(body).foldIndexed(0) { index, difference, value -> difference or (value.toInt() xor sealed[body.size + index].toInt()) }
        if (wrong != 0) throw BadPaddingException("Tag mismatch")
        return Cipher.crypt(kCCModeCTR, true, key, following(counter), body)
    }

    private fun tag(body: ByteArray): ByteArray =
        with(Cipher) { hash(body) xor crypt(kCCModeECB, true, key, null, counter) }.copyOf(tagBytes)

    /** 只有最后 32 位计数，满了绕回零。系统的计数器模式是整块进位，一条消息最多 16 MB，碰不到这个差别 */
    private fun following(counter: ByteArray): ByteArray {
        val next = counter.copyOf()
        for (index in BLOCK - 1 downTo BLOCK - 4) {
            next[index]++
            if (next[index].toInt() != 0) break
        }
        return next
    }

    /** 没有附加数据，末尾一块是正文的位数 */
    private fun hash(data: ByteArray): ByteArray {
        var high = 0L
        var low = 0L
        fun mix(first: Long, second: Long) {
            val x = high xor first
            val y = low xor second
            var newHigh = 0L
            var newLow = 0L
            for (index in 0 until 32) {
                val nibble = (if (index < 16) x ushr (60 - 4 * index) else y ushr (124 - 4 * index)).toInt() and 15
                newHigh = newHigh xor table[(index * 16 + nibble) * 2]
                newLow = newLow xor table[(index * 16 + nibble) * 2 + 1]
            }
            high = newHigh
            low = newLow
        }
        for (start in data.indices step BLOCK) mix(data.long(start), data.long(start + 8))
        mix(0L, data.size * 8L)
        return ByteArray(BLOCK) { ((if (it < 8) high ushr (56 - 8 * it) else low ushr (120 - 8 * it)) and 0xff).toByte() }
    }

    private fun ByteArray.long(from: Int): Long {
        var value = 0L
        for (index in from until from + 8) value = (value shl 8) or if (index < size) this[index].toLong() and 0xff else 0L
        return value
    }

    /** 每四位一组，各种取值乘上密钥的结果先算好 */
    private fun table(key: ByteArray): LongArray {
        val out = LongArray(32 * 16 * 2)
        var high = key.long(0)
        var low = key.long(8)
        for (bit in 0 until 128) {
            val weight = 8 shr (bit % 4)
            for (nibble in 1..15) if (nibble and weight != 0) {
                val slot = (bit / 4 * 16 + nibble) * 2
                out[slot] = out[slot] xor high
                out[slot + 1] = out[slot + 1] xor low
            }
            val carry = low and 1L
            low = (low ushr 1) or (high shl 63)
            high = (high ushr 1) xor if (carry != 0L) 0xe1L shl 56 else 0L
        }
        return out
    }
}
