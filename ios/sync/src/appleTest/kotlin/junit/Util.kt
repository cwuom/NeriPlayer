@file:Suppress("PackageDirectoryMismatch")

package java.util

typealias LinkedList<T> = kotlin.collections.ArrayDeque<T>

internal class LockedList<T>(private val values: MutableList<T>) : AbstractMutableList<T>() {
    override val size: Int get() = locked { values.size }
    override fun get(index: Int): T = locked { values[index] }
    override fun set(index: Int, element: T): T = locked { values.set(index, element) }
    override fun removeAt(index: Int): T = locked { values.removeAt(index) }
    override fun add(index: Int, element: T) = locked { values.add(index, element) }
    override fun add(element: T): Boolean = locked { values.add(element) }

    private inline fun <R> locked(block: () -> R): R = moe.ouom.neriplayer.kmp.jdk.synchronized(values, block)
}

class IdentityHashMap<K, V> {
    private val entries = ArrayList<Pair<K, V>>()
    operator fun get(key: K): V? = entries.firstOrNull { it.first === key }?.second
    fun getValue(key: K): V = entries.first { it.first === key }.second
    operator fun set(key: K, value: V) {
        entries.removeAll { it.first === key }
        entries += key to value
    }
}

/** 与 JDK 相同的线性同余序列，同一个种子得到同一串数 */
class Random(seed: Long) {
    private var state = (seed xor MULTIPLIER) and MASK
    private var spareGaussian: Double? = null

    private fun next(bits: Int): Int {
        state = (state * MULTIPLIER + 0xBL) and MASK
        return (state ushr (48 - bits)).toInt()
    }

    fun nextInt(): Int = next(32)
    fun nextInt(bound: Int): Int {
        if (bound and -bound == bound) return ((bound * next(31).toLong()) shr 31).toInt()
        while (true) {
            val bits = next(31)
            val value = bits % bound
            if (bits - value + (bound - 1) >= 0) return value
        }
    }
    fun nextInt(origin: Int, bound: Int): Int = origin + nextInt(bound - origin)
    fun nextLong(): Long = (next(32).toLong() shl 32) + next(32)
    fun nextBoolean(): Boolean = next(1) != 0
    fun nextDouble(): Double = ((next(26).toLong() shl 27) + next(27)) * (1.0 / (1L shl 53))
    fun nextGaussian(): Double {
        spareGaussian?.let { value -> return value.also { spareGaussian = null } }
        while (true) {
            val first = 2 * nextDouble() - 1
            val second = 2 * nextDouble() - 1
            val square = first * first + second * second
            if (square >= 1 || square == 0.0) continue
            val scale = kotlin.math.sqrt(-2 * kotlin.math.ln(square) / square)
            spareGaussian = second * scale
            return first * scale
        }
    }
    fun nextBytes(bytes: ByteArray) {
        var index = 0
        while (index < bytes.size) {
            var value = nextInt()
            repeat(minOf(4, bytes.size - index)) {
                bytes[index++] = value.toByte()
                value = value shr 8
            }
        }
    }

    private companion object {
        const val MULTIPLIER = 0x5DEECE66DL
        const val MASK = (1L shl 48) - 1
    }
}
