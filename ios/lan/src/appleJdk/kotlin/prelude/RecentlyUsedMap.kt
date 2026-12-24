@file:Suppress("PackageDirectoryMismatch")

package moe.ouom.neriplayer.kmp.jdk

/**
 * 可以按最近使用排序、也可以在放进新的一条之后淘汰最旧的一条。标准库自带的那个在苹果平台上不能继承
 *
 * 两个 [removeEldestEntry] 是同一个方法：JVM 上参数是平台类型，共用代码里两种写法都有
 */
open class LinkedHashMap<K, V>(capacity: Int = 16, @Suppress("UNUSED_PARAMETER") loadFactor: Float = 0.75f, private val byAccess: Boolean = false) :
    AbstractMutableMap<K, V>() {
    private val table = kotlin.collections.LinkedHashMap<K, V>(capacity)

    constructor(values: Map<K, V>) : this() { putAll(values) }

    protected open fun removeEldestEntry(eldest: Map.Entry<K, V>): Boolean = false
    protected open fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = false

    override val entries: MutableSet<MutableMap.MutableEntry<K, V>> get() = table.entries
    override val size: Int get() = table.size
    override fun containsKey(key: K): Boolean = table.containsKey(key)
    override fun clear() = table.clear()
    override fun remove(key: K): V? = table.remove(key)

    @Suppress("UNCHECKED_CAST")
    override fun get(key: K): V? {
        if (!byAccess || key !in table) return table[key]
        val value = table.remove(key) as V
        table[key] = value
        return value
    }

    override fun put(key: K, value: V): V? {
        val previous = if (byAccess) table.remove(key) else null
        val replaced = table.put(key, value) ?: previous
        val eldest = table.entries.first()
        if (removeEldestEntry(eldest as Map.Entry<K, V>) || removeEldestEntry(eldest as MutableMap.MutableEntry<K, V>?)) table.remove(eldest.key)
        return replaced
    }
}
