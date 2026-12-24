@file:Suppress("PackageDirectoryMismatch")

package java.util.concurrent

import moe.ouom.neriplayer.kmp.jdk.synchronized

typealias CancellationException = kotlin.coroutines.cancellation.CancellationException

/** 元素很少、访问不频繁，整张表共用一把锁就够。遍历看到的是那一刻的快照，之后的改动看不到 */
open class ConcurrentHashMap<K, V : Any> : AbstractMutableMap<K, V>() {
    private val table = HashMap<K, V>()

    private class Slot<K, V>(override val key: K, override val value: V, private val change: (K, V) -> Unit) : MutableMap.MutableEntry<K, V> {
        override fun setValue(newValue: V): V = value.also { change(key, newValue) }
        override fun toString(): String = "$key=$value"
    }

    override val size: Int get() = synchronized(this) { table.size }
    override val values: MutableCollection<V> get() = synchronized(this) { table.values.toMutableList() }
    override val keys: MutableSet<K> get() = synchronized(this) { table.keys.toMutableSet() }

    override val entries: MutableSet<MutableMap.MutableEntry<K, V>> get() {
        val slots = synchronized(this) { table.entries.map { Slot(it.key, it.value, ::set) } }
        return object : AbstractMutableSet<MutableMap.MutableEntry<K, V>>() {
            override val size: Int get() = slots.size
            override fun add(element: MutableMap.MutableEntry<K, V>): Boolean = throw UnsupportedOperationException()

            override fun iterator(): MutableIterator<MutableMap.MutableEntry<K, V>> = object : MutableIterator<MutableMap.MutableEntry<K, V>> {
                private var next = 0
                override fun hasNext(): Boolean = next < slots.size
                override fun next(): MutableMap.MutableEntry<K, V> = if (hasNext()) slots[next++] else throw NoSuchElementException()
                override fun remove() { this@ConcurrentHashMap.remove(slots[next - 1].key) }
            }
        }
    }

    override fun isEmpty(): Boolean = size == 0
    override fun containsKey(key: K): Boolean = synchronized(this) { key in table }
    override fun get(key: K): V? = synchronized(this) { table[key] }
    override fun put(key: K, value: V): V? = synchronized(this) { table.put(key, value) }
    override fun remove(key: K): V? = synchronized(this) { table.remove(key) }
    override fun clear() = synchronized(this) { table.clear() }
    operator fun set(key: K, value: V) { put(key, value) }
    fun remove(key: K, value: V): Boolean = synchronized(this) { (table[key] == value).also { if (it) table.remove(key) } }
    fun putIfAbsent(key: K, value: V): V? = synchronized(this) { table[key] ?: null.also { table[key] = value } }
    fun computeIfAbsent(key: K, create: (K) -> V): V = synchronized(this) { table[key] ?: create(key).also { table[key] = it } }

    fun compute(key: K, remap: (K, V?) -> V?): V? = synchronized(this) {
        remap(key, table[key]).also { if (it == null) table.remove(key) else table[key] = it }
    }

    fun computeIfPresent(key: K, remap: (K, V) -> V?): V? = compute(key) { _, value -> value?.let { remap(key, it) } }

    fun getOrPut(key: K, create: () -> V): V {
        get(key)?.let { return it }
        val created = create()
        return synchronized(this) { table.getOrPut(key) { created } }
    }

    companion object {
        fun <T> newKeySet(): MutableSet<T> = LockedSet()
    }
}

private class LockedSet<T> : AbstractMutableSet<T>() {
    private val values = LinkedHashSet<T>()
    override val size: Int get() = synchronized(this) { values.size }
    override fun contains(element: T): Boolean = synchronized(this) { element in values }
    override fun add(element: T): Boolean = synchronized(this) { values.add(element) }
    override fun remove(element: T): Boolean = synchronized(this) { values.remove(element) }
    override fun clear() = synchronized(this) { values.clear() }

    override fun iterator(): MutableIterator<T> {
        val snapshot = synchronized(this) { values.toList() }.iterator()
        return object : MutableIterator<T> {
            private var last: T? = null
            override fun hasNext(): Boolean = snapshot.hasNext()
            override fun next(): T = snapshot.next().also { last = it }
            @Suppress("UNCHECKED_CAST")
            override fun remove() { this@LockedSet.remove(last as T) }
        }
    }
}
