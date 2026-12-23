@file:Suppress("PackageDirectoryMismatch")

package java.util.concurrent

import moe.ouom.neriplayer.kmp.jdk.synchronized

typealias CancellationException = kotlin.coroutines.cancellation.CancellationException

/** 元素很少、访问不频繁，整张表共用一把锁就够。[keys]、[values]、[entries] 都是那一刻的快照，之后的改动看不到 */
open class ConcurrentHashMap<K, V : Any> {
    private val table = HashMap<K, V>()

    open val size: Int get() = synchronized(this) { table.size }
    val keys: Set<K> get() = synchronized(this) { table.keys.toSet() }
    val values: Collection<V> get() = synchronized(this) { table.values.toList() }
    val entries: Set<Map.Entry<K, V>> get() = synchronized(this) { table.toMap().entries }

    operator fun get(key: K): V? = synchronized(this) { table[key] }
    operator fun set(key: K, value: V) { synchronized(this) { table[key] = value } }
    fun getValue(key: K): V = get(key) ?: throw NoSuchElementException("Key $key is missing in the map.")
    fun remove(key: K): V? = synchronized(this) { table.remove(key) }
    fun clear() = synchronized(this) { table.clear() }
    fun putIfAbsent(key: K, value: V): V? = synchronized(this) { table[key] ?: null.also { table[key] = value } }
    fun filterKeys(predicate: (K) -> Boolean): Map<K, V> = synchronized(this) { table.filterKeys(predicate) }
    fun forEach(action: (Map.Entry<K, V>) -> Unit) = entries.forEach(action)

    fun getOrPut(key: K, create: () -> V): V {
        get(key)?.let { return it }
        val created = create()
        return synchronized(this) { table.getOrPut(key) { created } }
    }

    companion object {
        fun <T> newKeySet(): MutableSet<T> = LockedSet()
    }
}

/** 遍历的是快照，边遍历边删也没关系 */
private class LockedSet<T> : AbstractMutableSet<T>() {
    private val table = LinkedHashSet<T>()

    override val size: Int get() = synchronized(this) { table.size }
    override fun add(element: T): Boolean = synchronized(this) { table.add(element) }
    override fun remove(element: T): Boolean = synchronized(this) { table.remove(element) }
    override fun contains(element: T): Boolean = synchronized(this) { element in table }
    override fun clear() = synchronized(this) { table.clear() }
    override fun iterator(): MutableIterator<T> = synchronized(this) { table.toMutableSet() }.iterator()
}
