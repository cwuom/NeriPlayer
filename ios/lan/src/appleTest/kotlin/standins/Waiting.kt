@file:Suppress("PackageDirectoryMismatch")

package java.util.concurrent

import moe.ouom.neriplayer.kmp.jdk.Thread
import platform.Foundation.NSCondition
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSinceNow

class TimeoutException : Exception()

private class Gate {
    private val condition = NSCondition()

    fun <T> locked(block: () -> T): T {
        condition.lock()
        try { return block() } finally { condition.unlock() }
    }

    fun changed() = condition.broadcast()

    /** 时间到了还不满足就返回 false。要在 [locked] 里用 */
    fun waitUntil(amount: Long, unit: TimeUnit, ready: () -> Boolean): Boolean {
        val deadline = NSDate.dateWithTimeIntervalSinceNow(unit.toMillis(amount) / 1000.0)
        while (!ready()) if (!condition.waitUntilDate(deadline)) return ready()
        return true
    }
}

class CountDownLatch(private var count: Int) {
    private val gate = Gate()
    fun countDown() = gate.locked { if (count > 0) count--; gate.changed() }
    fun await(amount: Long, unit: TimeUnit): Boolean = gate.locked { gate.waitUntil(amount, unit) { count == 0 } }
}

class LinkedBlockingQueue<T> {
    private val gate = Gate()
    private val values = ArrayDeque<T>()
    fun put(value: T) = gate.locked { values += value; gate.changed() }
    fun isEmpty(): Boolean = gate.locked { values.isEmpty() }

    /** 与 Java 一样当作非空用，真的等不到时才为空 */
    @Suppress("UNCHECKED_CAST")
    fun poll(amount: Long, unit: TimeUnit): T = gate.locked { gate.waitUntil(amount, unit) { values.isNotEmpty() }; values.removeFirstOrNull() } as T
}

class ConcurrentLinkedQueue<T> : AbstractCollection<T>() {
    private val gate = Gate()
    private val values = ArrayList<T>()
    override val size: Int get() = gate.locked { values.size }
    override fun iterator(): Iterator<T> = gate.locked { values.toList() }.iterator()
    operator fun plusAssign(value: T) { gate.locked { values += value } }
}

/** 名字不能和正式代码里的 Future 一样，不然两个会串在一起 */
class FutureTask<T>(task: () -> T) {
    private val gate = Gate()
    private var outcome: Result<T>? = null

    init { Thread({ val result = runCatching(task); gate.locked { outcome = result; gate.changed() } }).start() }

    fun get(amount: Long, unit: TimeUnit): T = gate.locked { if (!gate.waitUntil(amount, unit) { outcome != null }) throw TimeoutException(); outcome!!.getOrThrow() }
}

class ExecutorService {
    fun <T> submit(task: () -> T): FutureTask<T> = FutureTask(task)
    fun shutdown() = Unit
    fun shutdownNow() = Unit
}

object Executors {
    fun newFixedThreadPool(@Suppress("UNUSED_PARAMETER") size: Int): ExecutorService = ExecutorService()
}
