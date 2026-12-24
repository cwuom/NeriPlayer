@file:Suppress("PackageDirectoryMismatch")

package java.math

enum class RoundingMode { HALF_UP }

/** 十进制的精确小数，[digits] 除以 10 的 [scale] 次方。数字都很短，按位算就够快 */
class BigDecimal private constructor(private val negative: Boolean, private val digits: String, private val scale: Int) {
    /** 和 JDK 一样取二进制小数的精确值，`0.1` 因此有五十多位 */
    constructor(value: Double) : this(value < 0, exact(value), (-exponent(value)).coerceAtLeast(0))

    operator fun plus(other: BigDecimal): BigDecimal {
        val common = maxOf(scale, other.scale)
        val left = digits + "0".repeat(common - scale)
        val right = other.digits + "0".repeat(common - other.scale)
        if (negative == other.negative) return BigDecimal(negative, add(left, right), common)
        val order = compare(left, right)
        return if (order >= 0) BigDecimal(negative && order > 0, subtract(left, right), common) else BigDecimal(other.negative, subtract(right, left), common)
    }

    operator fun times(other: BigDecimal): BigDecimal = BigDecimal(negative != other.negative, multiply(digits, other.digits), scale + other.scale)

    fun setScale(places: Int, @Suppress("UNUSED_PARAMETER") mode: RoundingMode): BigDecimal {
        if (scale <= places) return BigDecimal(negative, digits + "0".repeat(places - scale), places)
        val padded = digits.padStart(scale - places + 1, '0')
        val cut = padded.length - (scale - places)
        val kept = padded.substring(0, cut)
        return BigDecimal(negative, if (padded[cut] >= '5') add(kept, "1") else trim(kept), places)
    }

    fun stripTrailingZeros(): BigDecimal {
        if (digits == "0") return BigDecimal(false, "0", 0)
        val short = digits.trimEnd('0')
        return BigDecimal(negative, short, scale - (digits.length - short.length))
    }

    fun toPlainString(): String {
        val text = when {
            scale <= 0 -> if (digits == "0") "0" else digits + "0".repeat(-scale)
            else -> digits.padStart(scale + 1, '0').let { it.substring(0, it.length - scale) + "." + it.substring(it.length - scale) }
        }
        return if (negative && digits != "0") "-$text" else text
    }

    fun toDouble(): Double = toPlainString().toDouble()
    override fun toString(): String = toPlainString()

    companion object {
        /** [text] 是普通小数或者带指数的写法 */
        fun parse(text: String): BigDecimal {
            val exponent = text.substringAfter('E', "0").toInt()
            val body = text.substringBefore('E').removePrefix("-")
            val places = body.substringAfter('.', "").length
            val value = BigDecimal(text.startsWith("-"), trim(body.replace(".", "")), places - exponent)
            return if (value.scale >= 0) value else BigDecimal(value.negative, value.digits + "0".repeat(-value.scale), 0)
        }

        private fun exponent(value: Double): Int = ((value.toRawBits() ushr 52) and 0x7ff).toInt().coerceAtLeast(1) - 1075

        private fun exact(value: Double): String {
            require(value.isFinite()) { "Infinite or NaN" }
            val bits = value.toRawBits()
            val fraction = (bits and 0xfffffffffffffL) or if ((bits ushr 52) and 0x7ff == 0L) 0L else 1L shl 52
            val exponent = exponent(value)
            return multiply(fraction.toString(), power(if (exponent < 0) "5" else "2", kotlin.math.abs(exponent)))
        }

        private fun trim(digits: String): String = digits.trimStart('0').ifEmpty { "0" }

        private fun compare(left: String, right: String): Int {
            val (a, b) = trim(left) to trim(right)
            return if (a.length != b.length) a.length.compareTo(b.length) else a.compareTo(b)
        }

        private fun add(left: String, right: String): String = combine(left, right) { a, b, carry -> a + b + carry }
        private fun subtract(left: String, right: String): String = combine(left, right) { a, b, carry -> a - b + carry }

        private inline fun combine(left: String, right: String, step: (Int, Int, Int) -> Int): String {
            val size = maxOf(left.length, right.length) + 1
            val out = CharArray(size)
            var carry = 0
            for (index in 0 until size) {
                val value = step(left.digit(index), right.digit(index), carry)
                out[size - 1 - index] = '0' + value.mod(10)
                carry = value.floorDiv(10)
            }
            return trim(out.concatToString())
        }

        /** 从个位数起的第 [index] 位 */
        private fun String.digit(index: Int): Int = if (index < length) this[length - 1 - index] - '0' else 0

        private fun multiply(left: String, right: String): String {
            val sums = IntArray(left.length + right.length)
            for (i in left.indices) for (j in right.indices) sums[i + j] += left.digit(i) * right.digit(j)
            val out = CharArray(sums.size)
            var carry = 0
            for (index in sums.indices) {
                val value = sums[index] + carry
                out[sums.size - 1 - index] = '0' + value % 10
                carry = value / 10
            }
            return trim(out.concatToString())
        }

        private fun power(base: String, exponent: Int): String {
            var result = "1"
            var square = base
            var left = exponent
            while (left > 0) {
                if (left and 1 == 1) result = multiply(result, square)
                left = left shr 1
                if (left > 0) square = multiply(square, square)
            }
            return result
        }
    }
}
