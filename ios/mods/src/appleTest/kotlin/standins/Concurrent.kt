@file:Suppress("PackageDirectoryMismatch")

package java.util.concurrent

import moe.ouom.neriplayer.kmp.jdk.synchronized
import platform.Foundation.NSCondition
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSinceNow

/** 遍历看到的是那一刻的快照 */
class CopyOnWriteArrayList<T> : AbstractMutableList<T>() {
    @kotlin.concurrent.Volatile
    private var values: List<T> = emptyList()

    private fun change(update: MutableList<T>.() -> Unit) = synchronized(this) { values = values.toMutableList().apply(update) }

    override val size: Int get() = values.size
    override fun get(index: Int): T = values[index]
    override fun iterator(): MutableIterator<T> = values.toMutableList().iterator()
    override fun add(element: T): Boolean = true.also { change { add(element) } }
    override fun add(index: Int, element: T) = change { add(index, element) }
    override fun set(index: Int, element: T): T = get(index).also { change { set(index, element) } }
    override fun removeAt(index: Int): T = get(index).also { change { removeAt(index) } }
    override fun clear() = change { clear() }
}

class CountDownLatch(private var count: Int) {
    private val condition = NSCondition()

    fun countDown() {
        condition.lock()
        if (count > 0) count--
        condition.broadcast()
        condition.unlock()
    }

    fun await(amount: Long, unit: TimeUnit): Boolean {
        val deadline = NSDate.dateWithTimeIntervalSinceNow(unit.toMillis(amount) / 1000.0)
        condition.lock()
        try {
            while (count > 0) if (!condition.waitUntilDate(deadline)) return count == 0
            return true
        } finally {
            condition.unlock()
        }
    }
}
