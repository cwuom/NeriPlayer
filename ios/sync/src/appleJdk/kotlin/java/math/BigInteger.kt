@file:Suppress("PackageDirectoryMismatch")

package java.math

/** 只有公钥加密用得到的那几个运算，只支持非负数 */
class BigInteger private constructor(private val limbs: LongArray) : Comparable<BigInteger> {
    constructor(text: String, radix: Int) : this(parse(text, radix))

    constructor(signum: Int, magnitude: ByteArray) : this(fromBytes(magnitude)) {
        require(signum >= 0) { "negative numbers are not supported" }
    }

    fun modPow(exponent: BigInteger, modulus: BigInteger): BigInteger {
        val n = modulus.limbs
        val base = reduce(limbs, n)
        var result = LongArray(n.size).also { it[0] = 1 }
        for (limb in exponent.limbs.reversed()) {
            for (bit in 31 downTo 0) {
                result = multiplyMod(result, result, n)
                if ((limb ushr bit) and 1L != 0L) result = multiplyMod(result, base, n)
            }
        }
        return BigInteger(result)
    }

    /** 和 JVM 一样最高位是符号位，非负数首字节不小于 0x80 时前面补一个零 */
    fun toByteArray(): ByteArray {
        val all = ByteArray(limbs.size * 4) { index ->
            val fromEnd = limbs.size * 4 - 1 - index
            (limbs[fromEnd / 4] ushr (fromEnd % 4 * 8)).toByte()
        }
        val first = all.indexOfFirst { it.toInt() != 0 }
        if (first < 0) return byteArrayOf(0)
        val magnitude = all.copyOfRange(first, all.size)
        return if (magnitude[0] < 0) byteArrayOf(0) + magnitude else magnitude
    }

    fun bitLength(): Int = limbs.indexOfLast { it != 0L }.let { if (it < 0) 0 else it * 32 + 64 - limbs[it].countLeadingZeroBits() }

    override fun compareTo(other: BigInteger): Int {
        for (i in maxOf(limbs.size, other.limbs.size) - 1 downTo 0) {
            val order = (limbs.getOrNull(i) ?: 0L).compareTo(other.limbs.getOrNull(i) ?: 0L)
            if (order != 0) return order
        }
        return 0
    }

    override fun equals(other: Any?): Boolean = other is BigInteger && toByteArray().contentEquals(other.toByteArray())
    override fun hashCode(): Int = toByteArray().contentHashCode()

    companion object {
        private const val MASK = 0xffffffffL

        fun valueOf(value: Long): BigInteger {
            require(value >= 0) { "negative numbers are not supported" }
            return BigInteger(longArrayOf(value and MASK, value ushr 32))
        }

        private fun parse(text: String, radix: Int): LongArray {
            require(radix == 16) { "only hexadecimal numbers are supported" }
            val even = if (text.length % 2 == 0) text else "0$text"
            return fromBytes(ByteArray(even.length / 2) { even.substring(it * 2, it * 2 + 2).toInt(16).toByte() })
        }

        private fun fromBytes(bytes: ByteArray): LongArray {
            val out = LongArray(maxOf(1, (bytes.size + 3) / 4))
            for (i in bytes.indices) {
                val fromEnd = bytes.size - 1 - i
                out[fromEnd / 4] = out[fromEnd / 4] or ((bytes[i].toLong() and 0xff) shl (fromEnd % 4 * 8))
            }
            return out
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

        private fun reduce(value: LongArray, n: LongArray): LongArray {
            val one = LongArray(n.size).also { it[0] = 1 }
            if (compare(one, n) >= 0) return LongArray(n.size)
            val result = LongArray(n.size)
            for (limb in value.indices.reversed()) {
                for (bit in 31 downTo 0) {
                    addMod(result, result, n)
                    if ((value[limb] ushr bit) and 1L != 0L) addMod(result, one, n)
                }
            }
            return result
        }
    }
}
