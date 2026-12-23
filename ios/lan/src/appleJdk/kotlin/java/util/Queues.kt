@file:Suppress("PackageDirectoryMismatch")

package java.util.concurrent

import kotlin.concurrent.Volatile
import moe.ouom.neriplayer.kmp.jdk.synchronized
import platform.Foundation.NSCondition
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSinceNow

/** 放满 [capacity] 个以后 [offer] 就不收了 */
class LinkedBlockingQueue<T>(private val capacity: Int = Int.MAX_VALUE) {
    private val changed = NSCondition()
    private val values = ArrayDeque<T>()

    private inline fun <R> locked(block: () -> R): R {
        changed.lock()
        try {
            return block()
        } finally {
            changed.unlock()
        }
    }

    fun offer(value: T): Boolean = locked {
        (values.size < capacity).also {
            if (!it) return@also
            values += value
            changed.signal()
        }
    }

    fun add(value: T): Boolean = check(offer(value)) { "Queue full" }.let { true }
    fun put(value: T) { add(value) }
    fun clear() = locked { values.clear() }
    fun isEmpty(): Boolean = locked { values.isEmpty() }

    /** 与 Java 一样当作非空用，真的等不到时才为空 */
    @Suppress("UNCHECKED_CAST")
    fun poll(amount: Long, unit: TimeUnit): T = locked {
        val deadline = NSDate.dateWithTimeIntervalSinceNow(unit.toMillis(amount) / 1000.0)
        while (values.isEmpty()) if (!changed.waitUntilDate(deadline)) break
        values.removeFirstOrNull()
    } as T
}

/** 遍历看到的是那一刻的快照 */
class CopyOnWriteArrayList<T> : AbstractMutableList<T>() {
    @Volatile
    private var values: List<T> = emptyList()

    private inline fun <R> change(update: MutableList<T>.() -> R): R = synchronized(this) {
        val next = values.toMutableList()
        next.update().also { values = next }
    }

    override val size: Int get() = values.size
    override fun get(index: Int): T = values[index]
    override fun iterator(): MutableIterator<T> = values.toMutableList().iterator()
    override fun contains(element: T): Boolean = element in values
    override fun add(element: T): Boolean = change { add(element) }
    override fun add(index: Int, element: T) = change { add(index, element) }
    override fun set(index: Int, element: T): T = change { set(index, element) }
    override fun removeAt(index: Int): T = change { removeAt(index) }
    override fun remove(element: T): Boolean = change { remove(element) }
    override fun clear() = change { clear() }
}
