@file:Suppress("PackageDirectoryMismatch", "NOTHING_TO_INLINE")

package moe.ouom.neriplayer.kmp.jdk

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.Charset
import java.util.Locale
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.InvocationKind
import kotlin.contracts.contract
import kotlin.math.pow
import kotlin.reflect.KClass
import kotlin.time.Clock
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.IO
import platform.Foundation.NSCharacterSet
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSRecursiveLock

/*
 * JVM 上不用 import 就能用的那部分名字。
 *
 * 构建时会给每份共用源码补一行 `import moe.ouom.neriplayer.kmp.jdk.*`，安卓那边的源码一个字都不用改
 */

typealias Volatile = kotlin.concurrent.Volatile

/** 安卓用它告诉 Gson 不要存这个字段。这边不用 Gson，标着也没有作用 */
@Target(AnnotationTarget.FIELD, AnnotationTarget.PROPERTY)
annotation class Transient

object Charsets {
    val UTF_8: Charset = Charset.UTF_8
    val US_ASCII: Charset = Charset.US_ASCII
    val ISO_8859_1: Charset = Charset.ISO_8859_1
}

fun String.toByteArray(charset: Charset = Charset.UTF_8): ByteArray = charset.encode(this)
fun String.byteInputStream(charset: Charset = Charset.UTF_8): ByteArrayInputStream = ByteArrayInputStream(toByteArray(charset))
fun ByteArray.toString(charset: Charset): String = charset.decode(this, 0, size)
fun ByteArray.inputStream(): ByteArrayInputStream = ByteArrayInputStream(this)

@Suppress("FunctionName")
fun String(bytes: ByteArray, charset: Charset): String = charset.decode(bytes, 0, bytes.size)

@Suppress("FunctionName")
fun String(bytes: ByteArray, offset: Int, length: Int, charset: Charset): String = charset.decode(bytes, offset, length)

fun File.readText(charset: Charset = Charset.UTF_8): String = readBytes().toString(charset)
/** 末尾的换行后面没有东西时，不算一行 */
fun File.readLines(charset: Charset = Charset.UTF_8): List<String> = readText(charset).lines().let { if (it.last().isEmpty()) it.dropLast(1) else it }
fun File.writeText(text: String, charset: Charset = Charset.UTF_8) = writeBytes(text.toByteArray(charset))

fun String.lowercase(@Suppress("UNUSED_PARAMETER") locale: Locale): String = lowercase()
fun String.uppercase(@Suppress("UNUSED_PARAMETER") locale: Locale): String = uppercase()

const val DEFAULT_BUFFER_SIZE: Int = 8 * 1024

object System {
    private val started = TimeSource.Monotonic.markNow()

    fun currentTimeMillis(): Long = Clock.System.now().toEpochMilliseconds()
    fun nanoTime(): Long = started.elapsedNow().inWholeNanoseconds

    fun arraycopy(source: ByteArray, from: Int, target: ByteArray, to: Int, length: Int) {
        source.copyInto(target, to, from, from + length)
    }
}

/** 与 JDK 相同：已有值时用 [remap] 合并，返回现在的值。返回空的话去掉这一项 */
fun <K, V : Any> MutableMap<K, V>.merge(key: K, value: V, remap: (V, V) -> V?): V? {
    val old = this[key]
    val merged = if (old == null) value else remap(old, value)
    if (merged == null) remove(key) else this[key] = merged
    return merged
}

/** 数组必须有序；找不到时返回 `-插入位置 - 1`，与 JDK 相同 */
fun FloatArray.binarySearch(element: Float): Int {
    var low = 0
    var high = size - 1
    while (low <= high) {
        val middle = (low + high) ushr 1
        val order = this[middle].compareTo(element)
        if (order == 0) return middle
        if (order < 0) low = middle + 1 else high = middle - 1
    }
    return -(low + 1)
}

object Integer {
    fun rotateLeft(value: Int, bits: Int): Int = value.rotateLeft(bits)

    /** 32 位整数的二进制位首尾颠倒 */
    fun reverse(value: Int): Int {
        var bits = ((value and 0x55555555) shl 1) or ((value ushr 1) and 0x55555555)
        bits = ((bits and 0x33333333) shl 2) or ((bits ushr 2) and 0x33333333)
        bits = ((bits and 0x0f0f0f0f) shl 4) or ((bits ushr 4) and 0x0f0f0f0f)
        bits = ((bits and 0x00ff00ff) shl 8) or ((bits ushr 8) and 0x00ff00ff)
        return (bits shl 16) or (bits ushr 16)
    }
}

object Math {
    /** 标准库自带的随机数在原生平台不能多线程共用 */
    fun random(): Double = platform.posix.arc4random().toDouble() / 4294967296.0

    /** 正好在中间时往大的那边靠，和 Java 一样 */
    fun round(value: Float): Int = kotlin.math.floor(value + 0.5).let { if (it.isNaN()) 0 else it.toInt() }

    fun sqrt(value: Double): Double = kotlin.math.sqrt(value)
    fun sqrt(value: Long): Double = kotlin.math.sqrt(value.toDouble())

    fun incrementExact(value: Int): Int = if (value == Int.MAX_VALUE) throw ArithmeticException("integer overflow") else value + 1

    fun addExact(left: Long, right: Long): Long {
        val sum = left + right
        if ((left xor sum) and (right xor sum) < 0) throw ArithmeticException("long overflow")
        return sum
    }

    fun addExact(left: Int, right: Int): Int = toIntExact(left.toLong() + right)
    fun multiplyExact(left: Int, right: Int): Int = toIntExact(left.toLong() * right)

    fun multiplyExact(left: Long, right: Long): Long {
        val product = left * right
        if (left != 0L && (product / left != right || (left == -1L && right == Long.MIN_VALUE))) throw ArithmeticException("long overflow")
        return product
    }

    fun toIntExact(value: Long): Int = if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else throw ArithmeticException("integer overflow")
    fun pow(base: Double, exponent: Double): Double = base.pow(exponent)
    fun round(value: Double): Long = kotlin.math.floor(value + 0.5).toLong()
    fun floorMod(value: Int, modulus: Int): Int = value.mod(modulus)
    fun floorMod(value: Long, modulus: Long): Long = value.mod(modulus)
    fun floorDiv(value: Long, divisor: Long): Long = value.floorDiv(divisor)
}

object Character {
    const val MAX_RADIX = 36

    fun digit(char: Char, radix: Int): Int = char.digitToIntOrNull(radix) ?: -1
    fun isHighSurrogate(char: Char): Boolean = char.isHighSurrogate()
    fun isLowSurrogate(char: Char): Boolean = char.isLowSurrogate()
    fun toChars(codePoint: Int): CharArray = if (codePoint < 0x10000) charArrayOf(codePoint.toChar()) else charArrayOf(
        (0xD800 + ((codePoint - 0x10000) shr 10)).toChar(), (0xDC00 + ((codePoint - 0x10000) and 0x3FF)).toChar()
    )

    fun isValidCodePoint(codePoint: Int): Boolean = codePoint in 0..0x10FFFF
    fun charCount(codePoint: Int): Int = if (codePoint >= 0x10000) 2 else 1

    const val NON_SPACING_MARK: Byte = 6
    const val ENCLOSING_MARK: Byte = 7
    const val COMBINING_SPACING_MARK: Byte = 8
    const val START_PUNCTUATION: Byte = 21
    const val INITIAL_QUOTE_PUNCTUATION: Byte = 29

    fun getType(char: Char): Int = getType(char.code)

    /** 只分得清三种组合记号和两种左括号，其余一律返回 0 */
    fun getType(codePoint: Int): Int = when {
        codePoint >= 0x10000 -> if (NSCharacterSet.nonBaseCharacterSet.longCharacterIsMember(codePoint.toUInt())) NON_SPACING_MARK.toInt() else 0
        else -> when (codePoint.toChar().category) {
            CharCategory.NON_SPACING_MARK -> NON_SPACING_MARK.toInt()
            CharCategory.ENCLOSING_MARK -> ENCLOSING_MARK.toInt()
            CharCategory.COMBINING_SPACING_MARK -> COMBINING_SPACING_MARK.toInt()
            CharCategory.START_PUNCTUATION -> START_PUNCTUATION.toInt()
            CharCategory.INITIAL_QUOTE_PUNCTUATION -> INITIAL_QUOTE_PUNCTUATION.toInt()
            else -> 0
        }
    }

    /** 系统字符集把组合记号也算进字母，要另外排除 */
    fun isLetterOrDigit(codePoint: Int): Boolean =
        if (codePoint < 0x10000) codePoint.toChar().isLetterOrDigit()
        else NSCharacterSet.alphanumericCharacterSet.longCharacterIsMember(codePoint.toUInt()) && getType(codePoint) == 0

    /** 只分得清汉字、拉丁字母和其他文字 */
    enum class UnicodeScript {
        HAN, LATIN, OTHER;

        companion object {
            private val han = arrayOf(
                0x2E80..0x2E99, 0x2E9B..0x2EF3, 0x2F00..0x2FD5, 0x3005..0x3005, 0x3007..0x3007, 0x3021..0x3029, 0x3038..0x303B,
                0x3400..0x4DBF, 0x4E00..0x9FFF, 0xF900..0xFA6D, 0xFA70..0xFAD9, 0x16FE2..0x16FE3, 0x16FF0..0x16FF6,
                0x20000..0x2A6DF, 0x2A700..0x2EE5D, 0x2F800..0x2FA1D, 0x30000..0x33479
            )

            private val latin = arrayOf(
                0x41..0x5A, 0x61..0x7A, 0xAA..0xAA, 0xBA..0xBA, 0xC0..0xD6, 0xD8..0xF6, 0xF8..0x2B8, 0x2E0..0x2E4, 0x1D00..0x1D25,
                0x1D2C..0x1D5C, 0x1D62..0x1D65, 0x1D6B..0x1D77, 0x1D79..0x1DBE, 0x1E00..0x1EFF, 0x2071..0x2071, 0x207F..0x207F,
                0x2090..0x209C, 0x212A..0x212B, 0x2132..0x2132, 0x214E..0x214E, 0x2160..0x2188, 0x2C60..0x2C7F, 0xA722..0xA787,
                0xA78B..0xA7CD, 0xA7D0..0xA7DC, 0xA7F2..0xA7FF, 0xAB30..0xAB5A, 0xAB5C..0xAB64, 0xAB66..0xAB69, 0xFB00..0xFB06,
                0xFF21..0xFF3A, 0xFF41..0xFF5A, 0x10780..0x107BA, 0x1DF00..0x1DF2A
            )

            fun of(codePoint: Int): UnicodeScript = when {
                latin.any { codePoint in it } -> LATIN
                han.any { codePoint in it } -> HAN
                else -> OTHER
            }
        }
    }

    fun toLowerCase(codePoint: Int): Int =
        if (codePoint < 0x10000) codePoint.toChar().lowercaseChar().code else toChars(codePoint).concatToString().lowercase().codePointAt(0)
}

fun StringBuilder.appendCodePoint(codePoint: Int): StringBuilder = append(Character.toChars(codePoint).concatToString())

@Suppress("FunctionName")
fun String(bytes: ByteArray): String = Charset.UTF_8.decode(bytes, 0, bytes.size)

@Suppress("FunctionName")
fun String(chars: CharArray): String = chars.concatToString()

fun String.codePointAt(index: Int): Int {
    val high = this[index]
    if (!high.isHighSurrogate() || index + 1 >= length || !this[index + 1].isLowSurrogate()) return high.code
    return 0x10000 + ((high.code - 0xD800) shl 10) + (this[index + 1].code - 0xDC00)
}

fun String.codePointCount(start: Int, end: Int): Int {
    var count = 0
    var index = start
    while (index < end) {
        index += Character.charCount(codePointAt(index))
        count++
    }
    return count
}

fun createTempDirectory(parent: java.nio.file.Path, prefix: String): java.nio.file.Path =
    java.nio.file.Files.createDirectory(parent.resolve(prefix + java.io.randomName()))

/** iOS 给单个应用的内存远小于整机，按四分之一估算，封顶 512 MB */
class Runtime private constructor() {
    fun availableProcessors(): Int = NSProcessInfo.processInfo.activeProcessorCount.toInt()
    fun maxMemory(): Long = minOf(NSProcessInfo.processInfo.physicalMemory.toLong() / 4, 512L * 1024 * 1024)

    companion object {
        private val current = Runtime()
        fun getRuntime(): Runtime = current
    }
}

/**
 * 共用代码里的临界区都很短，也不会在里面等别的线程，全部排在同一把可重入锁上就不可能互相等死
 */
@PublishedApi
internal val globalLock = NSRecursiveLock()

@OptIn(ExperimentalContracts::class)
inline fun <T> synchronized(@Suppress("UNUSED_PARAMETER") lock: Any, block: () -> T): T {
    contract { callsInPlace(block, InvocationKind.EXACTLY_ONCE) }
    globalLock.lock()
    try {
        return block()
    } finally {
        globalLock.unlock()
    }
}

val <T : Any> KClass<T>.java: KClass<T> get() = this

inline val <T : Any> T.javaClass: KClass<out T> get() = this::class

fun <K, V> Map<K, V>.getOrDefault(key: K, default: V): V = this[key] ?: default
fun <K, V> MutableMap<K, V>.putIfAbsent(key: K, value: V): V? = this[key].also { if (it == null) this[key] = value }
fun <T> MutableCollection<T>.removeIf(predicate: (T) -> Boolean): Boolean = removeAll(predicate)

private fun <T> MutableCollection<T>.removeAll(predicate: (T) -> Boolean): Boolean {
    var removed = false
    val iterator = iterator()
    while (iterator.hasNext()) if (predicate(iterator.next())) {
        iterator.remove()
        removed = true
    }
    return removed
}

/** 只支持共用代码用到的 `%02x` 和 `%d`、`%s` */
fun String.Companion.format(@Suppress("UNUSED_PARAMETER") locale: java.util.Locale, pattern: String, vararg args: Any?): String = pattern.format(*args)

fun String.Companion.format(pattern: String, vararg args: Any?): String = pattern.format(*args)

fun String.format(@Suppress("UNUSED_PARAMETER") locale: java.util.Locale?, vararg args: Any?): String = format(*args)

fun String.format(vararg args: Any?): String {
    var next = 0
    return Regex("%(0\\d+)?([xds])").replace(this) { match ->
        val value = args[next++]
        val text = when (match.groupValues[2]) {
            "x" -> when (value) {
                is Byte -> (value.toInt() and 0xff).toString(16)
                is Long -> value.toULong().toString(16)
                else -> (value as Int).toUInt().toString(16)
            }
            else -> value.toString()
        }
        text.padStart(match.groupValues[1].ifEmpty { "0" }.toInt(), '0')
    }
}

val kotlinx.coroutines.Dispatchers.IO: CoroutineDispatcher get() = ioDispatcher

private val ioDispatcher: CoroutineDispatcher = with(kotlinx.coroutines.Dispatchers) { this.IO }

/** 排好序的一份，之后不会再变 */
fun <K, V> Map<K, V>.toSortedMap(comparator: Comparator<in K>): Map<K, V> =
    entries.sortedWith { first, second -> comparator.compare(first.key, second.key) }.associate { it.key to it.value }

fun <K : Comparable<K>, V> Map<K, V>.toSortedMap(): Map<K, V> = toSortedMap(naturalOrder())

/** 原生平台没有字符串池，原样返回 */
fun String.intern(): String = this
