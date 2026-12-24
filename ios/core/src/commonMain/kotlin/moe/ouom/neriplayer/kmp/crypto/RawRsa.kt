package moe.ouom.neriplayer.kmp.crypto

/** 无填充 RSA，公钥指数固定 65537。网易云只用它加密 16 字节会话密钥 */
internal object RawRsa {
    private const val MASK = 0xffffffffL

    fun encrypt(message: ByteArray, modulus: ByteArray): ByteArray {
        val limbs = (modulus.size + 3) / 4
        val n = toLimbs(modulus, limbs)
        val base = toLimbs(message, limbs)
        require(compare(base, n) < 0) { "message must be smaller than the modulus" }
        var power = base
        repeat(16) { power = multiplyMod(power, power, n) }
        return toBytes(multiplyMod(power, base, n), modulus.size)
    }

    private fun toLimbs(bytes: ByteArray, limbs: Int): LongArray {
        val out = LongArray(limbs)
        for (i in bytes.indices) {
            val fromEnd = bytes.size - 1 - i
            require(fromEnd / 4 < limbs || bytes[i].toInt() == 0) { "value is too large" }
            if (fromEnd / 4 < limbs) {
                out[fromEnd / 4] = out[fromEnd / 4] or ((bytes[i].toLong() and 0xff) shl (fromEnd % 4 * 8))
            }
        }
        return out
    }

    private fun toBytes(value: LongArray, size: Int): ByteArray = ByteArray(size) { index ->
        val fromEnd = size - 1 - index
        (value[fromEnd / 4] ushr (fromEnd % 4 * 8)).toByte()
    }

    private fun compare(a: LongArray, b: LongArray): Int {
        for (i in a.indices.reversed()) if (a[i] != b[i]) return a[i].compareTo(b[i])
        return 0
    }

    private fun subtract(a: LongArray, b: LongArray) {
        var borrow = 0L
        for (i in a.indices) {
            val difference = a[i] - b[i] - borrow
            a[i] = difference and MASK
            borrow = if (difference < 0) 1L else 0L
        }
    }

    /** a = a + b mod n，[a] 与 [b] 都小于 n */
    private fun addMod(a: LongArray, b: LongArray, n: LongArray) {
        var carry = 0L
        for (i in a.indices) {
            val sum = a[i] + b[i] + carry
            a[i] = sum and MASK
            carry = sum ushr 32
        }
        if (carry != 0L || compare(a, n) >= 0) subtract(a, n)
    }

    private fun multiplyMod(a: LongArray, b: LongArray, n: LongArray): LongArray {
        val result = LongArray(n.size)
        for (limb in b.indices.reversed()) {
            for (bit in 31 downTo 0) {
                addMod(result, result, n)
                if ((b[limb] ushr bit) and 1L != 0L) addMod(result, a, n)
            }
        }
        return result
    }
}
