@file:Suppress("PackageDirectoryMismatch")

package java.util

import moe.ouom.neriplayer.kmp.jdk.synchronized

object Collections {
    fun <K, V> unmodifiableMap(values: Map<K, V>): Map<K, V> = object : Map<K, V> by values {}
    fun <T> unmodifiableSet(values: Set<T>): Set<T> = object : Set<T> by values {}
    fun <T> unmodifiableList(values: List<T>): List<T> = object : List<T> by values {}
    fun <K, V> synchronizedMap(values: MutableMap<K, V>): MutableMap<K, V> = LockedMap(values)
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
