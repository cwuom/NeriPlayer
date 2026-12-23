@file:Suppress("PackageDirectoryMismatch")

package java.util.concurrent

import moe.ouom.neriplayer.kmp.jdk.synchronized

typealias CancellationException = kotlin.coroutines.cancellation.CancellationException

/** 元素很少、访问不频繁，整张表共用一把锁就够 */
class ConcurrentHashMap<K, V : Any> {
    private val entries = HashMap<K, V>()

    val size: Int get() = synchronized(this) { entries.size }
    /** 那一刻的快照，之后的改动看不到 */
    val values: Collection<V> get() = synchronized(this) { entries.values.toList() }

    operator fun get(key: K): V? = synchronized(this) { entries[key] }
    operator fun set(key: K, value: V) { synchronized(this) { entries[key] = value } }
    fun getValue(key: K): V = get(key) ?: throw NoSuchElementException("Key $key is missing in the map.")
    fun remove(key: K): V? = synchronized(this) { entries.remove(key) }
    fun putIfAbsent(key: K, value: V): V? = synchronized(this) { entries[key] ?: null.also { entries[key] = value } }
    fun filterKeys(predicate: (K) -> Boolean): Map<K, V> = synchronized(this) { entries.filterKeys(predicate) }

    fun getOrPut(key: K, create: () -> V): V {
        get(key)?.let { return it }
        val created = create()
        return synchronized(this) { entries.getOrPut(key) { created } }
    }

    companion object
}
