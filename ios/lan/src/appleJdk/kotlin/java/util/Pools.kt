@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("PackageDirectoryMismatch")

package java.util.concurrent

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.Volatile
import kotlinx.cinterop.convert
import moe.ouom.neriplayer.kmp.jdk.Runnable
import moe.ouom.neriplayer.kmp.jdk.Thread
import moe.ouom.neriplayer.kmp.jdk.synchronized
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_time
import platform.posix.QOS_CLASS_UTILITY

class RejectedExecutionException(message: String) : RuntimeException(message)

/** 没有等待名额的那一种用法：拿不到就算了 */
class Semaphore(private var permits: Int) {
    fun tryAcquire(): Boolean = synchronized(this) { (permits > 0).also { if (it) permits-- } }
    fun release() = synchronized(this) { permits++; Unit }
}

class SynchronousQueue<T>

fun interface ThreadFactory {
    fun newThread(task: Runnable): Thread
}

/** 来一件活开一条线程，满了就拒绝。原版会留着空闲线程等下一件，这里的活都是几秒到几分钟的传输，不差开线程的几十微秒 */
class ThreadPoolExecutor(
    @Suppress("UNUSED_PARAMETER") core: Int,
    private val maximum: Int,
    @Suppress("UNUSED_PARAMETER") keepAlive: Long,
    @Suppress("UNUSED_PARAMETER") unit: TimeUnit,
    @Suppress("UNUSED_PARAMETER") queue: SynchronousQueue<Runnable>,
    private val factory: ThreadFactory
) {
    private val running = AtomicInteger()
    @Volatile private var stopped = false

    fun execute(task: Runnable) {
        if (stopped) throw RejectedExecutionException("shut down")
        if (running.incrementAndGet() > maximum) {
            running.decrementAndGet()
            throw RejectedExecutionException("$maximum running")
        }
        factory.newThread { try { task.run() } finally { running.decrementAndGet() } }.start()
    }

    fun shutdownNow() { stopped = true }
}

interface Future<T> {
    fun cancel(mayInterrupt: Boolean): Boolean
}

/** 只用来到点做一件小事，不开线程，由系统计时 */
class ScheduledThreadPoolExecutor(@Suppress("UNUSED_PARAMETER") core: Int, @Suppress("UNUSED_PARAMETER") factory: (Runnable) -> Thread) {
    /** 取消以后本来就不再占着任务 */
    var removeOnCancelPolicy = true
    @Volatile private var stopped = false

    // 本来就没有线程要留着
    fun setKeepAliveTime(@Suppress("UNUSED_PARAMETER") time: Long, @Suppress("UNUSED_PARAMETER") unit: TimeUnit) = Unit
    fun allowCoreThreadTimeOut(@Suppress("UNUSED_PARAMETER") value: Boolean) = Unit

    fun schedule(task: Runnable, delay: Long, unit: TimeUnit): Future<*> {
        val pending = Pending(task)
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, unit.toNanos(delay)), dispatch_get_global_queue(QOS_CLASS_UTILITY.convert(), 0u)) {
            if (!stopped) pending.run()
        }
        return pending
    }

    fun shutdownNow() { stopped = true }

    private class Pending(task: Runnable) : Future<Unit> {
        private val task = AtomicReference<Runnable?>(task)
        fun run() { task.getAndSet(null)?.run() }
        override fun cancel(mayInterrupt: Boolean): Boolean = task.getAndSet(null) != null
    }
}
