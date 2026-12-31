package moe.ouom.neriplayer.core.player.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class InferenceThreadPoolGateTest {
    private val gate = InferenceThreadPoolGate()

    @Test
    fun `background work uses its own thread count while nothing plays`() {
        assertEquals(2, gate.loadForBackground(preferredThreads = 2) { it })
    }

    @Test
    fun `background work adopts the thread count of the playing model`() {
        gate.loadForPlayback(threads = 4) { "separator" }

        assertEquals(4, gate.loadForBackground(preferredThreads = 2) { it })

        gate.releaseForBackground()
        gate.releaseForPlayback()
        assertEquals(2, gate.loadForBackground(preferredThreads = 2) { it })
    }

    @Test
    fun `playback starts at once when the thread counts match`() {
        gate.loadForBackground(preferredThreads = 4) { "aligner" }

        assertEquals("separator", gate.loadForPlayback(threads = 4) { "separator" })
        assertFalse(gate.backgroundShouldYield)
    }

    @Test
    fun `playback waits until background work has released its model`() {
        gate.loadForBackground(preferredThreads = 2) { "aligner" }
        val loaded = CountDownLatch(1)
        val playback = thread { gate.loadForPlayback(threads = 4) { loaded.countDown() } }

        waitUntil { gate.backgroundShouldYield }
        assertEquals(1L, loaded.count)
        gate.releaseForBackground()

        assertTrue(loaded.await(10, TimeUnit.SECONDS))
        playback.join()
        assertFalse(gate.backgroundShouldYield)
    }

    @Test
    fun `background work cannot take its turn back while playback is waiting`() {
        gate.loadForBackground(preferredThreads = 2) { "aligner" }
        val playback = thread { gate.loadForPlayback(threads = 4) { "separator" } }
        waitUntil { gate.backgroundShouldYield }

        // 后台任务先排上队再释放，播放侧还没载入时它一定要等
        var backgroundThreads = 0
        val background = thread { gate.loadForBackground(preferredThreads = 2) { backgroundThreads = it } }
        waitUntil { background.state == Thread.State.WAITING }
        gate.releaseForBackground()
        playback.join()
        background.join()
        assertEquals(4, backgroundThreads)
    }

    @Test
    fun `two background models share the thread count until both are gone`() {
        gate.loadForBackground(preferredThreads = 2) { "aligner" }
        assertEquals("the second one adapts", 2, gate.loadForBackground(preferredThreads = 5) { it })
        val loaded = CountDownLatch(1)
        val playback = thread { gate.loadForPlayback(threads = 4) { loaded.countDown() } }
        waitUntil { gate.backgroundShouldYield }

        gate.releaseForBackground()
        assertFalse("the other one still uses the pool", loaded.await(200, TimeUnit.MILLISECONDS))
        gate.releaseForBackground()

        assertTrue(loaded.await(10, TimeUnit.SECONDS))
        playback.join()
    }

    @Test
    fun `a model that did not load leaves the thread count free`() {
        assertNull(gate.loadForPlayback<String>(threads = 4) { null })
        assertThrows(IllegalStateException::class.java) { gate.loadForPlayback<String>(threads = 4) { error("broken") } }
        assertNull(gate.loadForBackground<String>(preferredThreads = 3) { null })

        assertEquals("separator", gate.loadForPlayback(threads = 1) { "separator" })
    }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "condition was not met" }
            Thread.onSpinWait()
        }
    }
}
