@file:OptIn(kotlinx.cinterop.BetaInteropApi::class, kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch")

package java.util

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import moe.ouom.neriplayer.kmp.jdk.toByteArray
import platform.Foundation.ISOCountryCodes
import platform.Foundation.NSData
import platform.Foundation.NSLocale
import platform.Foundation.base64EncodedDataWithOptions
import platform.Foundation.create
import platform.Foundation.currentLocale
import platform.Foundation.localeIdentifier

typealias ArrayDeque<T> = kotlin.collections.ArrayDeque<T>

/**
 * 按键排好序的映射。
 *
 * 用有序数组加二分查找，共用代码里的键最多几千个，插入时的搬移比平衡树还快
 */
class TreeMap<K, V>(private val comparator: Comparator<in K>? = null) : AbstractMutableMap<K, V>() {
    private class Slot<K, V>(override val key: K, override var value: V) : MutableMap.MutableEntry<K, V> {
        override fun setValue(newValue: V): V = value.also { value = newValue }
        override fun equals(other: Any?): Boolean = other is Map.Entry<*, *> && other.key == key && other.value == value
        override fun hashCode(): Int = key.hashCode() xor value.hashCode()
        override fun toString(): String = "$key=$value"
    }

    private val slots = ArrayList<Slot<K, V>>()

    constructor(values: Map<K, V>) : this() { putAll(values) }

    @Suppress("UNCHECKED_CAST")
    private fun compare(left: K, right: K): Int = comparator?.compare(left, right) ?: (left as Comparable<K>).compareTo(right)

    private fun find(key: K): Int = slots.binarySearch { compare(it.key, key) }

    override fun get(key: K): V? = find(key).let { if (it >= 0) slots[it].value else null }
    override fun containsKey(key: K): Boolean = find(key) >= 0

    override fun put(key: K, value: V): V? {
        val index = if (slots.isNotEmpty() && compare(slots.last().key, key) < 0) -slots.size - 1 else find(key)
        if (index >= 0) return slots[index].setValue(value)
        slots.add(-index - 1, Slot(key, value))
        return null
    }

    override fun remove(key: K): V? = find(key).let { if (it >= 0) slots.removeAt(it).value else null }
    override fun clear() = slots.clear()

    fun firstKey(): K = slots.first().key
    fun lastKey(): K = slots.last().key
    fun firstEntry(): Map.Entry<K, V>? = slots.firstOrNull()
    fun pollFirstEntry(): Map.Entry<K, V>? = slots.removeFirstOrNull()

    override val entries: MutableSet<MutableMap.MutableEntry<K, V>> = object : AbstractMutableSet<MutableMap.MutableEntry<K, V>>() {
        override val size: Int get() = slots.size
        override fun add(element: MutableMap.MutableEntry<K, V>): Boolean = throw UnsupportedOperationException()

        override fun iterator(): MutableIterator<MutableMap.MutableEntry<K, V>> = object : MutableIterator<MutableMap.MutableEntry<K, V>> {
            private var next = 0
            override fun hasNext(): Boolean = next < slots.size
            override fun next(): MutableMap.MutableEntry<K, V> = if (hasNext()) slots[next++] else throw NoSuchElementException()
            override fun remove() { slots.removeAt(--next) }
        }
    }
}

/** 二叉堆，次序由比较器决定；比较结果相等时不保证先后，和 JDK 一样 */
class PriorityQueue<T>(private val comparator: Comparator<in T>) {
    constructor(capacity: Int, comparator: Comparator<in T>) : this(comparator)

    private val heap = ArrayList<T>()
    val size: Int get() = heap.size

    fun isEmpty(): Boolean = heap.isEmpty()
    fun isNotEmpty(): Boolean = heap.isNotEmpty()
    fun peek(): T? = heap.firstOrNull()
    fun offer(value: T): Boolean = add(value)
    operator fun plusAssign(value: T) { add(value) }

    fun add(value: T): Boolean {
        heap.add(value)
        var index = heap.lastIndex
        while (index > 0) {
            val parent = (index - 1) / 2
            if (comparator.compare(heap[index], heap[parent]) >= 0) break
            swap(index, parent)
            index = parent
        }
        return true
    }

    fun poll(): T? {
        if (heap.isEmpty()) return null
        val first = heap[0]
        val last = heap.removeAt(heap.lastIndex)
        if (heap.isNotEmpty()) {
            heap[0] = last
            sink()
        }
        return first
    }

    fun remove(): T = poll() ?: throw NoSuchElementException()

    private fun sink() {
        var index = 0
        while (true) {
            var smallest = index
            for (child in 2 * index + 1..2 * index + 2) {
                if (child < heap.size && comparator.compare(heap[child], heap[smallest]) < 0) smallest = child
            }
            if (smallest == index) return
            swap(index, smallest)
            index = smallest
        }
    }

    private fun swap(left: Int, right: Int) {
        val value = heap[left]
        heap[left] = heap[right]
        heap[right] = value
    }
}

/**
 * 键被回收后条目自动失效；失效的条目在表变大时顺手清掉
 */
@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
class WeakHashMap<K : Any, V> {
    private class Slot<K : Any, V>(key: K, val value: V) {
        val key = kotlin.native.ref.WeakReference(key)
    }

    private val buckets = HashMap<Int, List<Slot<K, V>>>()
    private var sweepAt = 1024

    operator fun get(key: K): V? = buckets[key.hashCode()]?.firstOrNull { it.key.get() == key }?.value

    operator fun set(key: K, value: V) {
        if (buckets.size >= sweepAt) sweep()
        val hash = key.hashCode()
        buckets[hash] = buckets[hash].orEmpty().filter { slot -> slot.key.get().let { it != null && it != key } } + Slot(key, value)
    }

    private fun sweep() {
        val iterator = buckets.iterator()
        while (iterator.hasNext()) if (iterator.next().value.all { it.key.get() == null }) iterator.remove()
        sweepAt = maxOf(1024, buckets.size * 2)
    }
}

/** [name] 是 `zh_Hans_CN` 这种写法 */
class Locale private constructor(val name: String, val language: String, val script: String, val country: String) {
    constructor(language: String, country: String = "") : this(listOf(language, country).filter { it.isNotEmpty() }.joinToString("_"), language, "", country)

    fun toLanguageTag(): String = listOf(language, script, country).filter { it.isNotEmpty() }.joinToString("-").ifEmpty { "und" }
    override fun equals(other: Any?): Boolean = other is Locale && other.name == name
    override fun hashCode(): Int = name.hashCode()
    override fun toString(): String = name

    companion object {
        val US = Locale("en", "US")
        val ROOT = Locale("")

        private var chosen: Locale? = null

        fun getDefault(): Locale = chosen ?: NSLocale.currentLocale.localeIdentifier.substringBefore('@').let(::parse)
        fun setDefault(locale: Locale) { chosen = locale }
        fun getISOCountries(): Array<String> = NSLocale.ISOCountryCodes.map { it.toString() }.toTypedArray()
        fun forLanguageTag(tag: String): Locale = parse(tag)

        private fun parse(text: String): Locale {
            val parts = text.split('_', '-')
            return Locale(
                parts.joinToString("_"), parts.first(),
                parts.drop(1).firstOrNull { it.length == 4 }.orEmpty(),
                parts.drop(1).firstOrNull { it.length == 2 || (it.length == 3 && it.all(Char::isDigit)) }.orEmpty()
            )
        }
    }
}

@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
class UUID private constructor(private val value: kotlin.uuid.Uuid) {
    override fun toString(): String = value.toHexDashString()
    override fun equals(other: Any?): Boolean = other is UUID && other.value == value
    override fun hashCode(): Int = value.hashCode()

    companion object {
        fun randomUUID(): UUID = UUID(kotlin.uuid.Uuid.random())
        fun fromString(text: String): UUID = UUID(kotlin.uuid.Uuid.parseHexDash(text))

        /** 第 3 版：同样的内容永远得到同一个编号 */
        fun nameUUIDFromBytes(name: ByteArray): UUID {
            val hash = java.security.MessageDigest.getInstance("MD5").digest(name)
            hash[6] = (hash[6].toInt() and 0x0f or 0x30).toByte()
            hash[8] = (hash[8].toInt() and 0x3f or 0x80).toByte()
            return UUID(kotlin.uuid.Uuid.fromByteArray(hash))
        }
    }
}

@OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
object Base64 {
    private val encoder = Encoder(kotlin.io.encoding.Base64.Default)
    private val decoder = Decoder(kotlin.io.encoding.Base64.Default)

    fun getEncoder(): Encoder = encoder
    fun getDecoder(): Decoder = decoder
    fun getMimeDecoder(): Decoder = Decoder(kotlin.io.encoding.Base64.Mime)
    fun getUrlEncoder(): Encoder = Encoder(kotlin.io.encoding.Base64.UrlSafe)
    fun getUrlDecoder(): Decoder = Decoder(kotlin.io.encoding.Base64.UrlSafe)

    class Encoder internal constructor(private val format: kotlin.io.encoding.Base64) {
        fun withoutPadding(): Encoder = Encoder(format.withPadding(kotlin.io.encoding.Base64.PaddingOption.ABSENT))
        fun encodeToString(bytes: ByteArray): String = if (this === encoder) encode(bytes).decodeToString() else format.encode(bytes)

        /** 几兆的封面和网络内容也走这里，系统的实现快得多 */
        fun encode(bytes: ByteArray): ByteArray =
            if (this === encoder) bytes.asData { it.base64EncodedDataWithOptions(0u).toByteArray() } else format.encodeToByteArray(bytes)
    }

    class Decoder internal constructor(format: kotlin.io.encoding.Base64) {
        private val format = format.withPadding(kotlin.io.encoding.Base64.PaddingOption.PRESENT_OPTIONAL)
        fun decode(text: String): ByteArray = decode(text.encodeToByteArray())

        /** 系统的实现不认没有补齐的写法，也不说哪里错了，它不认的再交给 Kotlin */
        fun decode(bytes: ByteArray): ByteArray =
            (if (this === decoder) bytes.asData { NSData.create(base64EncodedData = it, options = 0u)?.toByteArray() } else null) ?: format.decode(bytes)
    }

    /** 只借用数组，不复制。[use] 里不能把它留到外面 */
    private inline fun <T> ByteArray.asData(use: (NSData) -> T): T =
        if (isEmpty()) use(NSData()) else usePinned { use(NSData.create(bytesNoCopy = it.addressOf(0), length = size.convert(), freeWhenDone = false)) }
}
