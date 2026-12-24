@file:Suppress("PackageDirectoryMismatch")

package java.util.concurrent

import kotlin.time.TimeSource
import moe.ouom.neriplayer.kmp.jdk.Runnable
import moe.ouom.neriplayer.kmp.jdk.Thread
import platform.Foundation.NSCondition
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSinceNow

class RejectedExecutionException(message: String = "executor is shut down") : RuntimeException(message)

fun interface ThreadFactory {
    fun newThread(task: Runnable): Thread
}

interface Future<T> {
    fun cancel(mayInterruptIfRunning: Boolean): Boolean
}

interface ScheduledExecutorService {
    fun execute(command: Runnable)
    fun schedule(command: Runnable, delay: Long, unit: TimeUnit): Future<*>
    fun scheduleWithFixedDelay(command: Runnable, initialDelay: Long, delay: Long, unit: TimeUnit): Future<*>
    fun shutdown()
}

object Executors {
    fun newSingleThreadScheduledExecutor(threads: ThreadFactory): ScheduledExecutorService = ScheduledThreadPoolExecutor(1, threads)
}

/** 只支持一条线程，第一次有活时才创建。时间没到的任务按到点的先后排，到点的按提交的先后执行 */
class ScheduledThreadPoolExecutor(threads: Int, private val factory: ThreadFactory) : ScheduledExecutorService {
    /** 和 JDK 的同名开关含义相同，这里只支持取消就移除、关闭后只做完已经到点的 */
    var removeOnCancelPolicy: Boolean = true
    var executeExistingDelayedTasksAfterShutdownPolicy: Boolean = false
    var continueExistingPeriodicTasksAfterShutdownPolicy: Boolean = false

    private inner class Task(val command: Runnable, val order: Long, var dueMs: Long, val delayed: Boolean, val repeatMs: Long?) : Future<Unit> {
        var cancelled = false

        override fun cancel(mayInterruptIfRunning: Boolean): Boolean = locked {
            if (cancelled) return false
            cancelled = true
            tasks.remove(this)
        }
    }

    private val started = TimeSource.Monotonic.markNow()
    private val condition = NSCondition()
    private val tasks = ArrayList<Task>()
    private var sequence = 0L
    private var isRunning = false
    private var isShutdown = false
    private var keepAliveMs = 0L
    /** 没活时线程留多久，为空就一直留着 */
    private var idleMs: Long? = null

    init {
        require(threads == 1) { "only one thread is supported" }
    }

    private fun after(ms: Long) = NSDate.dateWithTimeIntervalSinceNow(ms / 1000.0)
    private fun now(): Long = started.elapsedNow().inWholeMilliseconds

    private inline fun <T> locked(block: () -> T): T {
        condition.lock()
        try {
            return block()
        } finally {
            condition.unlock()
        }
    }

    override fun execute(command: Runnable) { submit(command, 0, delayed = false, repeatMs = null) }
    override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): Future<*> = submit(command, unit.toMillis(delay), delayed = true, repeatMs = null)
    override fun scheduleWithFixedDelay(command: Runnable, initialDelay: Long, delay: Long, unit: TimeUnit): Future<*> =
        submit(command, unit.toMillis(initialDelay), delayed = true, repeatMs = unit.toMillis(delay))

    private fun submit(command: Runnable, delayMs: Long, delayed: Boolean, repeatMs: Long?): Task = locked {
        if (isShutdown) throw RejectedExecutionException()
        val task = Task(command, sequence++, now() + delayMs.coerceAtLeast(0), delayed, repeatMs)
        tasks += task
        if (!isRunning) {
            isRunning = true
            factory.newThread(::work).start()
        }
        condition.signal()
        task
    }

    fun setKeepAliveTime(time: Long, unit: TimeUnit) = locked { keepAliveMs = unit.toMillis(time) }
    fun allowCoreThreadTimeOut(value: Boolean) = locked { idleMs = keepAliveMs.takeIf { value } }

    /** 还没开始的一概不做了 */
    fun shutdownNow() = locked {
        isShutdown = true
        tasks.clear()
        condition.signal()
    }

    override fun shutdown() = locked {
        isShutdown = true
        tasks.removeAll { it.delayed }
        condition.signal()
    }

    private fun next(): Task? = locked {
        while (true) {
            val first = tasks.minWithOrNull(compareBy(Task::dueMs, Task::order))
            val idle = idleMs
            when {
                first == null && isShutdown -> return null
                first == null && idle == null -> condition.wait()
                first == null -> if (!condition.waitUntilDate(after(idle!!)) && tasks.isEmpty()) {
                    isRunning = false
                    return null
                }
                first.dueMs <= now() -> return first.also(tasks::remove)
                else -> condition.waitUntilDate(after(first.dueMs - now()))
            }
        }
        @Suppress("UNREACHABLE_CODE") null
    }

    private fun work() {
        while (true) {
            val task = next() ?: return
            // 单个任务出错不影响后面的，出过错的周期任务不再继续，与 JDK 相同
            val failed = runCatching { task.command.run() }.isFailure
            if (task.repeatMs == null || failed) continue
            locked {
                if (!task.cancelled && !isShutdown) {
                    task.dueMs = now() + task.repeatMs
                    tasks += task
                }
            }
        }
    }
}
