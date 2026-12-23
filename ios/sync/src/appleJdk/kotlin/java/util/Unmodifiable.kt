@file:Suppress("PackageDirectoryMismatch")

package java.util

import moe.ouom.neriplayer.kmp.jdk.synchronized

object Collections {
    fun <K, V> unmodifiableMap(values: Map<K, V>): Map<K, V> = object : Map<K, V> by values {}
    fun <T> unmodifiableSet(values: Set<T>): Set<T> = object : Set<T> by values {}
    fun <T> unmodifiableList(values: List<T>): List<T> = object : List<T> by values {}
    fun <K, V> synchronizedMap(values: MutableMap<K, V>): MutableMap<K, V> = LockedMap(values)

    /** 只接这一种表：用它记住一批对象，看的是不是同一个 */
    fun <T> newSetFromMap(map: IdentityHashMap<T, Boolean>): MutableSet<T> = object : AbstractMutableSet<T>() {
        override val size: Int get() = map.entries.size
        override fun add(element: T): Boolean = (map[element] == null).also { if (it) map[element] = true }
        override fun remove(element: T): Boolean = map.entries.removeAll { it.first === element }

        override fun iterator(): MutableIterator<T> = object : MutableIterator<T> {
            private val source = map.entries.iterator()
            override fun hasNext(): Boolean = source.hasNext()
            override fun next(): T = source.next().first
            override fun remove() = source.remove()
        }
    }
}

/** 遍历看到的是那一刻的快照 */
private class LockedMap<K, V>(private val inner: MutableMap<K, V>) : AbstractMutableMap<K, V>() {
    override val size: Int get() = synchronized(this) { inner.size }
    override val entries: MutableSet<MutableMap.MutableEntry<K, V>> get() = synchronized(this) { LinkedHashMap(inner).entries }
    override fun containsKey(key: K): Boolean = synchronized(this) { inner.containsKey(key) }
    override fun get(key: K): V? = synchronized(this) { inner[key] }
    override fun put(key: K, value: V): V? = synchronized(this) { inner.put(key, value) }
    override fun remove(key: K): V? = synchronized(this) { inner.remove(key) }
    override fun clear() = synchronized(this) { inner.clear() }
}

/** 按“是不是同一个对象”来找，不看内容相不相等。只用在很少几个元素的地方 */
class IdentityHashMap<K, V> {
    internal val entries = ArrayList<Pair<K, V>>()

    operator fun get(key: K): V? = entries.firstOrNull { it.first === key }?.second
    fun getValue(key: K): V = entries.first { it.first === key }.second

    operator fun set(key: K, value: V) {
        entries.removeAll { it.first === key }
        entries += key to value
    }
}
