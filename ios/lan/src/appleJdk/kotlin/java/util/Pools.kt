@file:Suppress("PackageDirectoryMismatch")

package java.util.concurrent

import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.Volatile
import moe.ouom.neriplayer.kmp.jdk.Runnable
import moe.ouom.neriplayer.kmp.jdk.Thread
import moe.ouom.neriplayer.kmp.jdk.synchronized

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
