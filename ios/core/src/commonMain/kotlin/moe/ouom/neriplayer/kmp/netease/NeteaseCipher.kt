package moe.ouom.neriplayer.kmp.netease

import kotlin.io.encoding.Base64
import moe.ouom.neriplayer.kmp.crypto.Aes128
import moe.ouom.neriplayer.kmp.crypto.Md5
import moe.ouom.neriplayer.kmp.crypto.RawRsa
import moe.ouom.neriplayer.kmp.crypto.decodeHex
import moe.ouom.neriplayer.kmp.crypto.secureRandomBytes
import moe.ouom.neriplayer.kmp.crypto.toHex
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException

/** 与安卓端 NeteaseCrypto 相同的请求加密 */
internal object NeteaseCipher {
    private const val BASE62 = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    private val presetKey = "0CoJUm6Qyw8W8jud".encodeToByteArray()
    private val iv = "0102030405060708".encodeToByteArray()
    private val eapiKey = "e82ckenh8dichen8".encodeToByteArray()
    private const val PUBLIC_KEY =
        "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDgtQn2JZ34ZC28NWYpAUd98iZ37BUrX/aKzmFb" +
            "t7clFSs6sXqHauqKWqdtLkF2KexO40H1YTX8z2lSgBBOAxLsvaklV8k4cBFK9snQXE9/DDaFt6Rr7iVZ" +
            "MldczhC0JNgTz+SHXT6CBHuX3e9SdB1Ua44oncaTWz7OBGLbCiK45wIDAQAB"

    /** 1024 位公钥的 DER 结构固定：模数从第 29 字节开始，占 128 字节 */
    private val modulus: ByteArray by lazy { Base64.decode(PUBLIC_KEY).copyOfRange(29, 29 + 128) }

    // 海外搜索结果用的密钥，见安卓端 NeteaseAbroadCipher
    private const val ABROAD_KEY = "fuck~#\$%^&*(458"
    private const val ABROAD_BLOCK = 64

    fun weapi(json: String, sessionKey: String = randomKey()): Map<String, String> {
        val first = Base64.encode(Aes128.encryptCbc(json.encodeToByteArray(), presetKey, iv))
        val params = Base64.encode(Aes128.encryptCbc(first.encodeToByteArray(), sessionKey.encodeToByteArray(), iv))
        val encSecKey = RawRsa.encrypt(sessionKey.reversed().encodeToByteArray(), modulus).toHex()
        return mapOf("params" to params, "encSecKey" to encSecKey)
    }

    fun eapi(encodedPath: String, json: String): Map<String, String> {
        val path = encodedPath.replace("/eapi", "/api")
        val digest = Md5.hex("nobody${path}use${json}md5forencrypt")
        val message = "$path-36cd479b6b5-$json-36cd479b6b5-$digest"
        return mapOf("params" to Aes128.encryptEcb(message.encodeToByteArray(), eapiKey).toHex().uppercase())
    }

    private fun randomKey(): String = buildString(16) {
        // 丢掉会造成取模偏差的字节，保证 62 个字符等概率
        while (length < 16) {
            for (byte in secureRandomBytes(24)) {
                val value = byte.toInt() and 0xff
                if (value < 248 && length < 16) append(BASE62[value % 62])
            }
        }
    }

    fun decryptAbroad(cipherHex: String): String {
        val cipher = try {
            decodeHex(cipherHex.trim())
        } catch (error: IllegalArgumentException) {
            throw NeriException(ErrorKind.BAD_RESPONSE, "abroad payload is not hex", error)
        }
        if (cipher.isEmpty() || cipher.size % ABROAD_BLOCK != 0) {
            throw NeriException(ErrorKind.BAD_RESPONSE, "abroad payload size ${cipher.size}")
        }
        val rawKey = ABROAD_KEY.encodeToByteArray()
        val key = IntArray(ABROAD_BLOCK) { rawKey[it % rawKey.size].toInt() and 0xff }
        val inverse = Aes128.inverseSbox
        val plain = ByteArray(cipher.size)
        var chain = key
        for (offset in cipher.indices step ABROAD_BLOCK) {
            val block = IntArray(ABROAD_BLOCK) { cipher[offset + it].toInt() and 0xff }
            for (i in 0 until ABROAD_BLOCK) {
                val substituted = inverse[inverse[block[i]]]
                val unchained = ((substituted xor chain[i]) - chain[i]) and 0xff
                plain[offset + i] = (unchained xor key[i]).toByte()
            }
            chain = block
        }
        val tail = plain.size - 4
        val length = (0 until 4).fold(0) { sum, i -> (sum shl 8) or (plain[tail + i].toInt() and 0xff) }
        if (length !in 0..tail) throw NeriException(ErrorKind.BAD_RESPONSE, "abroad payload length $length")
        return plain.decodeToString(0, length)
    }
}
