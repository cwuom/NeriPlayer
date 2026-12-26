package moe.ouom.neriplayer.ui.tv.phone

import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.experimental.xor

/**
 * 解开手机网页发来的内容，和 `assets/tv/phone_entry.html` 里的算法是一对
 *
 * 局域网里的网页没有 https，浏览器不给用自带的加密接口，所以两边都只用 HMAC-SHA256：
 * 用它算出和内容一样长的一串字节来异或，再用它验内容有没有被改过。密钥只在二维码里，不经过网络
 */
internal object PhoneEntryCipher {
    private const val NonceBytes = 16
    private const val CheckBytes = 32

    /** 格式：16 字节随机数、密文、32 字节校验。对不上返回空 */
    fun open(message: ByteArray, key: ByteArray): ByteArray? {
        if (message.size < NonceBytes + CheckBytes) return null
        val sealed = message.copyOfRange(0, message.size - CheckBytes)
        val check = message.copyOfRange(sealed.size, message.size)
        if (!MessageDigest.isEqual(check, hmac(hmac(key, "check".toByteArray()), sealed))) return null
        val cipherKey = hmac(key, "cipher".toByteArray())
        val nonce = sealed.copyOfRange(0, NonceBytes)
        val body = sealed.copyOfRange(NonceBytes, sealed.size)
        for (start in body.indices step CheckBytes) {
            val stream = hmac(cipherKey, nonce + ByteBuffer.allocate(Int.SIZE_BYTES).putInt(start / CheckBytes).array())
            for (index in start until minOf(start + CheckBytes, body.size)) body[index] = body[index] xor stream[index - start]
        }
        return body
    }

    private fun hmac(key: ByteArray, message: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, algorithm)) }.doFinal(message)
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

internal fun String.hexToBytes(): ByteArray? {
    if (length % 2 != 0) return null
    return ByteArray(length / 2) { index ->
        val high = Character.digit(this[index * 2], 16)
        val low = Character.digit(this[index * 2 + 1], 16)
        if (high < 0 || low < 0) return null
        (high * 16 + low).toByte()
    }
}
