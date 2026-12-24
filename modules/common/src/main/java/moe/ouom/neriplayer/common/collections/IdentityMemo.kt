package moe.ouom.neriplayer.common.collections

import java.util.IdentityHashMap

/**
 * 列表每次只变一两项时，沿用其余各项上次的计算结果
 *
 * 按对象引用认人，因此只适合装不可变对象。只保留最近一份列表用到的结果，不会越积越多
 */
class IdentityMemo<T : Any, R : Any>(private val compute: (T) -> R) {
    private var known = IdentityHashMap<T, R>()
    private var source: List<T> = emptyList()
    private var results: List<R> = emptyList()

    /** 结果与 [items] 一一对应；内容没变时返回同一个列表，调用方可以据此跳过后面的整理 */
    @Synchronized
    fun mapEach(items: List<T>): List<R> {
        if (holdsSameItems(items)) return results
        val next = IdentityHashMap<T, R>(items.size)
        val snapshot = ArrayList<T>(items.size)
        val mapped = ArrayList<R>(items.size)
        for (item in items) {
            val result = next[item] ?: (known[item] ?: compute(item)).also { next[item] = it }
            snapshot += item
            mapped += result
        }
        known = next
        source = snapshot
        results = mapped
        return mapped
    }

    private fun holdsSameItems(items: List<T>): Boolean {
        if (items.size != source.size) return false
        val previous = source.iterator()
        return items.all { it === previous.next() }
    }
}
