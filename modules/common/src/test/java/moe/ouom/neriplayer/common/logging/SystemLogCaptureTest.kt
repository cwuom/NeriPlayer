package moe.ouom.neriplayer.common.logging

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemLogCaptureTest {
    private val lines = CopyOnWriteArrayList<String>()
    private val commands = CopyOnWriteArrayList<List<String>>()

    @Test
    fun `a dropped connection resumes from the last received line`() {
        val resumed = CountDownLatch(1)
        val blocked = BlockingProcess()
        val capture = SystemLogCapture(
            onLine = lines::add,
            startProcess = { command ->
                commands += command
                if (commands.size == 1) {
                    FinishedProcess("--------- beginning of main\n2026-12-16 10:00:00.123  12  34 I ExoPlayerImpl: Init\n")
                } else {
                    resumed.countDown()
                    blocked
                }
            },
            sleep = {}
        )

        capture.start()
        assertTrue(resumed.await(5, TimeUnit.SECONDS))

        assertEquals(SystemLogCapture.BACKFILL_LINES.toString(), commands[0].last())
        assertEquals("2026-12-16 10:00:00.123", commands[1].last())
        assertTrue(lines.any { it.endsWith("ExoPlayerImpl: Init") })
        assertTrue(capture.isRunning)

        capture.stop()
        assertFalse(capture.isRunning)
        assertTrue(blocked.destroyed.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun `a device that refuses logcat stops after a few attempts`() {
        val finished = CountDownLatch(1)
        val delays = CopyOnWriteArrayList<Long>()
        val capture = SystemLogCapture(
            onLine = { line ->
                lines += line
                if ("capture stopped" in line) finished.countDown()
            },
            startProcess = { command ->
                commands += command
                if (commands.size % 2 == 0) throw IOException("logcat is not available")
                FinishedProcess("logcat: Unexpected EOF! Permission denied\n")
            },
            sleep = delays::add
        )

        capture.start()
        assertTrue(finished.await(5, TimeUnit.SECONDS))

        assertEquals(SystemLogCapture.MAX_EMPTY_RUNS, commands.size)
        assertEquals(delays.sorted(), delays)
    }

    @Test
    fun `lines from before the logs were cleared are not captured again`() {
        val finished = CountDownLatch(1)
        val blocked = BlockingProcess()
        val capture = SystemLogCapture(
            onLine = lines::add,
            startProcess = { command ->
                commands += command
                if (commands.size == 1) {
                    FinishedProcess(
                        "2026-12-16 09:59:59.999  1  2 I Tag: before\n2026-12-16 10:00:00.000  1  2 I Tag: after\n"
                    )
                } else {
                    finished.countDown()
                    blocked
                }
            },
            sleep = {}
        )
        capture.ignoreBefore = "2026-12-16 10:00:00.000"

        capture.start()
        assertTrue(finished.await(5, TimeUnit.SECONDS))
        capture.stop()

        assertTrue(lines.none { it.endsWith("before") })
        assertTrue(lines.any { it.endsWith("after") })
    }

    @Test
    fun `only complete timestamps are used to resume`() {
        assertEquals(
            "2026-12-16 10:00:00.123",
            SystemLogCapture.logcatTimestamp("2026-12-16 10:00:00.123  1  2 W AudioTrack: x")
        )
        assertEquals(null, SystemLogCapture.logcatTimestamp("--------- beginning of crash"))
    }

    private open class FinishedProcess(output: String) : Process() {
        private val input = ByteArrayInputStream(output.toByteArray())
        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun getInputStream(): InputStream = input
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int = 0
        override fun exitValue(): Int = 0
        override fun destroy() = Unit
    }

    private class BlockingProcess : FinishedProcess("") {
        val destroyed = CountDownLatch(1)
        override fun getInputStream(): InputStream = object : InputStream() {
            override fun read(): Int {
                destroyed.await()
                throw IOException("stream closed")
            }
        }
        override fun destroy() = destroyed.countDown()
    }
}
