package java.util.concurrent

import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import moe.ouom.neriplayer.kmp.jdk.Thread

/** 局域网和模组共用的那一个计时线程池 */
class ExecutorsTest {
    private val threads = AtomicLong()
    private val pool = ScheduledThreadPoolExecutor(1) { task -> Thread(task, "test").also { threads.incrementAndGet() } }

    private fun run(delayMs: Long = 0) = CountDownLatch(1).also { done -> pool.schedule({ done.countDown() }, delayMs, TimeUnit.MILLISECONDS) }

    @Test
    fun anIdleThreadLeavesAndComesBackWhenThereIsWork() {
        pool.setKeepAliveTime(50, TimeUnit.MILLISECONDS)
        pool.allowCoreThreadTimeOut(true)
        assertTrue(run().await(5, TimeUnit.SECONDS))
        assertTrue(run().await(5, TimeUnit.SECONDS))
        assertEquals(1, threads.get())
        Thread.sleep(400)
        assertTrue(run(20).await(5, TimeUnit.SECONDS))
        assertEquals(2, threads.get())
        pool.shutdownNow()
    }

    @Test
    fun shuttingDownAtOnceDropsWhatIsWaiting() {
        val late = run(delayMs = 200)
        val cancelled = CountDownLatch(1)
        assertTrue(pool.schedule({ cancelled.countDown() }, 50, TimeUnit.MILLISECONDS).cancel(false))
        pool.shutdownNow()
        assertTrue(!late.await(500, TimeUnit.MILLISECONDS) && !cancelled.await(1, TimeUnit.MILLISECONDS))
        assertFailsWith<RejectedExecutionException> { run() }
    }
}
