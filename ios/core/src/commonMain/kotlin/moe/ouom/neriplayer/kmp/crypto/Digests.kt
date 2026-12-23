package moe.ouom.neriplayer.kmp.crypto

private const val HEX_DIGITS = "0123456789abcdef"

internal fun ByteArray.toHex(): String = buildString(size * 2) {
    for (byte in this@toHex) {
        val value = byte.toInt() and 0xff
        append(HEX_DIGITS[value ushr 4])
        append(HEX_DIGITS[value and 0x0f])
    }
}

internal fun decodeHex(text: String): ByteArray {
    require(text.length % 2 == 0) { "hex length must be even" }
    return ByteArray(text.length / 2) { index ->
        val high = text[index * 2].digitToIntOrNull(16)
        val low = text[index * 2 + 1].digitToIntOrNull(16)
        require(high != null && low != null) { "not a hex string" }
        ((high shl 4) or low).toByte()
    }
}

/** 把消息补齐成 64 字节整数倍，[bigEndianLength] 区分 SHA 与 MD5 的长度写法 */
private fun padded(message: ByteArray, bigEndianLength: Boolean): ByteArray {
    val total = ((message.size + 8) / 64 + 1) * 64
    val out = message.copyOf(total)
    out[message.size] = 0x80.toByte()
    val bits = message.size.toLong() * 8L
    for (i in 0 until 8) {
        val shift = if (bigEndianLength) (7 - i) * 8 else i * 8
        out[total - 8 + i] = (bits ushr shift).toByte()
    }
    return out
}

internal object Md5 {
    private val shifts = intArrayOf(
        7, 12, 17, 22, 5, 9, 14, 20, 4, 11, 16, 23, 6, 10, 15, 21
    )
    private val table = IntArray(64) { index ->
        (kotlin.math.abs(kotlin.math.sin(index + 1.0)) * 4294967296.0).toLong().toInt()
    }

    fun digest(message: ByteArray): ByteArray {
        val data = padded(message, bigEndianLength = false)
        var a0 = 0x67452301
        var b0 = 0xefcdab89.toInt()
        var c0 = 0x98badcfe.toInt()
        var d0 = 0x10325476
        val words = IntArray(16)
        for (offset in data.indices step 64) {
            for (i in 0 until 16) {
                val p = offset + i * 4
                words[i] = (data[p].toInt() and 0xff) or
                    ((data[p + 1].toInt() and 0xff) shl 8) or
                    ((data[p + 2].toInt() and 0xff) shl 16) or
                    ((data[p + 3].toInt() and 0xff) shl 24)
            }
            var a = a0
            var b = b0
            var c = c0
            var d = d0
            for (i in 0 until 64) {
                val round = i / 16
                val f: Int
                val g: Int
                when (round) {
                    0 -> { f = (b and c) or (b.inv() and d); g = i }
                    1 -> { f = (d and b) or (d.inv() and c); g = (5 * i + 1) and 15 }
                    2 -> { f = b xor c xor d; g = (3 * i + 5) and 15 }
                    else -> { f = c xor (b or d.inv()); g = (7 * i) and 15 }
                }
                val sum = a + f + table[i] + words[g]
                a = d
                d = c
                c = b
                b += sum.rotateLeft(shifts[round * 4 + (i and 3)])
            }
            a0 += a
            b0 += b
            c0 += c
            d0 += d
        }
        val out = ByteArray(16)
        intArrayOf(a0, b0, c0, d0).forEachIndexed { word, value ->
            for (i in 0 until 4) out[word * 4 + i] = (value ushr (i * 8)).toByte()
        }
        return out
    }

    fun hex(text: String): String = digest(text.encodeToByteArray()).toHex()
}

internal object Sha256 {
    private val k = constants(
        "428a2f98 71374491 b5c0fbcf e9b5dba5 3956c25b 59f111f1 923f82a4 ab1c5ed5 " +
        "d807aa98 12835b01 243185be 550c7dc3 72be5d74 80deb1fe 9bdc06a7 c19bf174 " +
        "e49b69c1 efbe4786 0fc19dc6 240ca1cc 2de92c6f 4a7484aa 5cb0a9dc 76f988da " +
        "983e5152 a831c66d b00327c8 bf597fc7 c6e00bf3 d5a79147 06ca6351 14292967 " +
        "27b70a85 2e1b2138 4d2c6dfc 53380d13 650a7354 766a0abb 81c2c92e 92722c85 " +
        "a2bfe8a1 a81a664b c24b8b70 c76c51a3 d192e819 d6990624 f40e3585 106aa070 " +
        "19a4c116 1e376c08 2748774c 34b0bcb5 391c0cb3 4ed8aa4a 5b9cca4f 682e6ff3 " +
        "748f82ee 78a5636f 84c87814 8cc70208 90befffa a4506ceb bef9a3f7 c67178f2 "
    )
    private val initial = constants("6a09e667 bb67ae85 3c6ef372 a54ff53a 510e527f 9b05688c 1f83d9ab 5be0cd19")

    private fun constants(text: String): IntArray =
        text.trim().split(' ').map { it.toLong(16).toInt() }.toIntArray()

    fun digest(message: ByteArray): ByteArray {
        val data = padded(message, bigEndianLength = true)
        val h = initial.copyOf()
        val w = IntArray(64)
        for (offset in data.indices step 64) {
            for (i in 0 until 16) {
                val p = offset + i * 4
                w[i] = ((data[p].toInt() and 0xff) shl 24) or
                    ((data[p + 1].toInt() and 0xff) shl 16) or
                    ((data[p + 2].toInt() and 0xff) shl 8) or
                    (data[p + 3].toInt() and 0xff)
            }
            for (i in 16 until 64) {
                val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
                val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }
            val v = h.copyOf()
            for (i in 0 until 64) {
                val s1 = v[4].rotateRight(6) xor v[4].rotateRight(11) xor v[4].rotateRight(25)
                val choice = (v[4] and v[5]) xor (v[4].inv() and v[6])
                val t1 = v[7] + s1 + choice + k[i] + w[i]
                val s0 = v[0].rotateRight(2) xor v[0].rotateRight(13) xor v[0].rotateRight(22)
                val majority = (v[0] and v[1]) xor (v[0] and v[2]) xor (v[1] and v[2])
                val t2 = s0 + majority
                for (j in 7 downTo 1) v[j] = v[j - 1]
                v[4] += t1
                v[0] = t1 + t2
            }
            for (i in 0 until 8) h[i] += v[i]
        }
        val out = ByteArray(32)
        h.forEachIndexed { word, value ->
            for (i in 0 until 4) out[word * 4 + i] = (value ushr ((3 - i) * 8)).toByte()
        }
        return out
    }
}

internal fun hmacSha256Hex(key: String, message: String): String {
    val rawKey = key.encodeToByteArray()
    val block = (if (rawKey.size > 64) Sha256.digest(rawKey) else rawKey).copyOf(64)
    val inner = ByteArray(64) { (block[it].toInt() xor 0x36).toByte() }
    val outer = ByteArray(64) { (block[it].toInt() xor 0x5c).toByte() }
    return Sha256.digest(outer + Sha256.digest(inner + message.encodeToByteArray())).toHex()
}
