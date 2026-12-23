package moe.ouom.neriplayer.mod.sandbox

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 脚本用的纯计算工具：编码、摘要、加解密、压缩
 *
 * 全部在隔离进程里就地算完，不跨进程，也不需要任何权限
 */
internal object ScriptTransforms {
    private const val MAX_OUTPUT_BYTES = 16 * 1024 * 1024
    private const val MAX_RANDOM_BYTES = 65_536
    private const val GCM_TAG_BITS = 128
    private const val HEX_DIGITS = "0123456789abcdef"
    private val random by lazy { SecureRandom() }
    private val cipherMode = Regex("aes-(128|192|256)-(cbc|ecb|ctr|gcm)")
    private val pemMark = Regex("-----[A-Z ]+-----")

    fun apply(
        operation: String,
        text: String?,
        first: ByteArray?,
        second: ByteArray?,
        third: ByteArray?
    ): ByteArray = when (operation.substringBefore('.')) {
        "utf8", "hex", "base64" -> convert(operation, text, first)
        "digest" -> digest(operation.substringAfter('.'), required(first))
        "hmac" -> hmac(operation.substringAfter('.'), required(first), required(second))
        "cipher" -> cipher(operation == "cipher.encrypt", requiredText(text), required(first), required(second), third)
        "rsa" -> rsaEncrypt(operation.substringAfter('.'), requiredText(text), required(first))
        "random" -> randomBytes(requiredText(text))
        "zlib" -> if (operation == "zlib.deflate") deflate(required(first)) else inflate(required(first))
        else -> throw IllegalArgumentException("unknown operation: $operation")
    }

    fun decodeUtf8(latin1: String): String = String(latin1.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)

    private fun convert(operation: String, text: String?, data: ByteArray?): ByteArray = when (operation) {
        "utf8.encode" -> requiredText(text).toByteArray(Charsets.UTF_8)
        "hex.encode" -> hexEncode(required(data))
        "hex.decode" -> hexDecode(requiredText(text))
        "base64.encode" -> Base64.getEncoder().encode(required(data))
        "base64.decode" -> base64Decode(requiredText(text))
        else -> throw IllegalArgumentException("unknown operation: $operation")
    }

    private fun hexEncode(data: ByteArray): ByteArray {
        val result = ByteArray(data.size * 2)
        data.forEachIndexed { index, value ->
            result[index * 2] = HEX_DIGITS[(value.toInt() shr 4) and 0xF].code.toByte()
            result[index * 2 + 1] = HEX_DIGITS[value.toInt() and 0xF].code.toByte()
        }
        return result
    }

    private fun hexDecode(text: String): ByteArray {
        require(text.length % 2 == 0) { "hex text must have an even length" }
        return ByteArray(text.length / 2) { index ->
            val high = Character.digit(text[index * 2], 16)
            val low = Character.digit(text[index * 2 + 1], 16)
            require(high >= 0 && low >= 0) { "invalid hex text" }
            ((high shl 4) or low).toByte()
        }
    }

    /** 与 Node 的 Buffer.from 一样宽松：忽略空白，同时接受标准与 URL 安全字母表 */
    private fun base64Decode(text: String): ByteArray {
        val normalized = StringBuilder(text.length)
        for (char in text) {
            when {
                char == '-' -> normalized.append('+')
                char == '_' -> normalized.append('/')
                char == '=' || char.isWhitespace() -> Unit
                else -> normalized.append(char)
            }
        }
        return Base64.getDecoder().decode(normalized.toString())
    }

    private fun digest(algorithm: String, data: ByteArray): ByteArray =
        MessageDigest.getInstance(digestName(algorithm)).digest(data)

    private fun digestName(algorithm: String): String = when (algorithm) {
        "md5" -> "MD5"
        "sha1" -> "SHA-1"
        "sha256" -> "SHA-256"
        "sha512" -> "SHA-512"
        else -> throw IllegalArgumentException("unsupported digest: $algorithm")
    }

    private fun hmac(algorithm: String, key: ByteArray, data: ByteArray): ByteArray {
        val name = "Hmac" + digestName(algorithm).replace("-", "")
        return Mac.getInstance(name).apply { init(SecretKeySpec(key, name)) }.doFinal(data)
    }

    private fun cipher(encrypt: Boolean, mode: String, data: ByteArray, key: ByteArray, iv: ByteArray?): ByteArray {
        val (bits, chaining) = cipherMode.matchEntire(mode.lowercase())?.destructured
            ?: throw IllegalArgumentException("unsupported cipher: $mode")
        require(key.size * 8 == bits.toInt()) { "$mode needs a ${bits.toInt() / 8} byte key" }
        val padding = if (chaining == "cbc" || chaining == "ecb") "PKCS5Padding" else "NoPadding"
        val instance = Cipher.getInstance("AES/${chaining.uppercase()}/$padding")
        val direction = if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE
        val secret = SecretKeySpec(key, "AES")
        when (chaining) {
            "ecb" -> instance.init(direction, secret)
            // 校验值接在密文后面，和浏览器的 AES-GCM 一样
            "gcm" -> instance.init(direction, secret, GCMParameterSpec(GCM_TAG_BITS, required(iv)))
            else -> instance.init(direction, secret, IvParameterSpec(required(iv)))
        }
        return instance.doFinal(data)
    }

    /** 公钥可以是整段 PEM，也可以只有中间的 base64 */
    private fun rsaEncrypt(padding: String, publicKey: String, data: ByteArray): ByteArray {
        val key = KeyFactory.getInstance("RSA")
            .generatePublic(X509EncodedKeySpec(base64Decode(pemMark.replace(publicKey, "")))) as RSAPublicKey
        val transformation = when (padding) {
            "encrypt", "none" -> return rawRsa(key, data)
            "pkcs1" -> "RSA/ECB/PKCS1Padding"
            "oaep" -> "RSA/ECB/OAEPWithSHA-1AndMGF1Padding"
            else -> throw IllegalArgumentException("unsupported padding: $padding")
        }
        return Cipher.getInstance(transformation).apply { init(Cipher.ENCRYPT_MODE, key) }.doFinal(data)
    }

    /** 无填充的教科书 RSA，洛雪脚本用它生成网易云请求参数；不足模长时左侧补零 */
    private fun rawRsa(key: RSAPublicKey, data: ByteArray): ByteArray {
        val size = (key.modulus.bitLength() + 7) / 8
        val message = BigInteger(1, data)
        require(message < key.modulus) { "message is too long for this RSA key" }
        val encrypted = message.modPow(key.publicExponent, key.modulus).toByteArray()
        val result = ByteArray(size)
        val length = minOf(encrypted.size, size)
        encrypted.copyInto(result, size - length, encrypted.size - length)
        return result
    }

    private fun randomBytes(size: String): ByteArray {
        val count = size.toDoubleOrNull()?.toInt() ?: -1
        require(count in 0..MAX_RANDOM_BYTES) { "size must be between 0 and $MAX_RANDOM_BYTES" }
        return ByteArray(count).also(random::nextBytes)
    }

    private fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater()
        try {
            deflater.setInput(data)
            deflater.finish()
            return drain { buffer -> if (deflater.finished()) 0 else deflater.deflate(buffer) }
        } finally {
            deflater.end()
        }
    }

    private fun inflate(data: ByteArray): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(data)
            return drain { buffer ->
                val count = if (inflater.finished()) 0 else inflater.inflate(buffer)
                require(count > 0 || inflater.finished()) { "incomplete zlib data" }
                count
            }
        } finally {
            inflater.end()
        }
    }

    private inline fun drain(read: (ByteArray) -> Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = read(buffer)
            if (count <= 0) return output.toByteArray()
            require(output.size() + count <= MAX_OUTPUT_BYTES) { "output is too large" }
            output.write(buffer, 0, count)
        }
    }

    private fun required(data: ByteArray?): ByteArray = requireNotNull(data) { "missing binary argument" }

    private fun requiredText(text: String?): String = requireNotNull(text) { "missing text argument" }
}
