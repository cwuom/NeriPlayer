package moe.ouom.neriplayer.common.logging

import android.util.Log
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LogFileSinkTest {
    @get:Rule val temporary = TemporaryFolder()

    private val job = Job()
    private val scope = CoroutineScope(Dispatchers.Default + job)

    @After fun stopWriter() = job.cancel()

    // 后台协程每次先等很久，写盘时机完全由测试里的 drain 决定
    private fun sink(capacity: Int = 16, maxFileBytes: Long = 1_000_000, onNewFile: () -> Unit = {}) =
        LogFileSink(scope, capacity, batchDelayMs = 60_000, maxFileBytes = maxFileBytes, onNewFile = onNewFile)

    @Test fun `entries queued before the file is opened are written in order under the header`() {
        val sink = sink()
        sink.offer { "first\n" }
        sink.offer { "second\n" }

        sink.open(temporary.root, "log_a") { "HEADER\n" }
        sink.offer { "third\n" }
        sink.drain()

        assertEquals("HEADER\nfirst\nsecond\nthird\n", File(temporary.root, "log_a.txt").readText())
    }

    @Test fun `a full queue keeps the newest entries and reports how many were lost`() {
        val sink = sink(capacity = 2)
        repeat(5) { index -> sink.offer { "line $index\n" } }

        sink.open(temporary.root, "log_a") { "" }
        sink.drain()

        assertEquals(
            "--- 3 earlier entries dropped: log queue was full ---\nline 3\nline 4\n",
            File(temporary.root, "log_a.txt").readText()
        )
    }

    @Test fun `a full file continues in a new part that repeats the header`() {
        var opened = 0
        val sink = sink(maxFileBytes = 24) { opened += 1 }
        sink.open(temporary.root, "log_a") { "HEADER\n" }
        listOf("0123456789\n", "abcdefghij\n").forEach { line ->
            sink.offer { line }
            sink.drain()
        }

        assertEquals("HEADER\n0123456789\n", File(temporary.root, "log_a.txt").readText())
        assertEquals("HEADER\nabcdefghij\n", File(temporary.root, "log_a_p2.txt").readText())
        assertEquals(File(temporary.root, "log_a_p2.txt"), sink.activeFile)
        assertEquals(2, opened)
    }

    @Test fun `a file deleted from the log page is recreated with its header`() {
        val sink = sink()
        sink.open(temporary.root, "log_a") { "HEADER\n" }
        sink.offer { "before\n" }
        sink.drain()
        assertTrue(File(temporary.root, "log_a.txt").delete())

        sink.offer { "after\n" }
        sink.drain()

        assertEquals("HEADER\nafter\n", File(temporary.root, "log_a.txt").readText())
    }

    @Test fun `closing writes what is queued and ignores later entries until reopened`() {
        val sink = sink()
        sink.open(temporary.root, "log_a") { "" }
        sink.offer { "kept\n" }
        sink.close()
        sink.offer { "ignored\n" }

        assertNull(sink.activeFile)
        sink.open(temporary.root, "log_b") { "" }
        sink.offer { "again\n" }
        sink.drain()

        assertEquals("kept\n", File(temporary.root, "log_a.txt").readText())
        assertEquals("again\n", File(temporary.root, "log_b.txt").readText())
    }

    @Test fun `turning logging on later starts with the remembered entries and never repeats queued ones`() {
        val queued = LogFileSink(scope, capacity = 16, batchDelayMs = 60_000, history = RecentLogBuffer(8))
        queued.offer(entry("queued"))
        queued.open(temporary.root, "log_a") { "" }
        queued.drain()

        val reopened = LogFileSink(scope, capacity = 16, batchDelayMs = 60_000, history = RecentLogBuffer(8))
        reopened.close()
        reopened.offer(entry("remembered"))
        reopened.open(temporary.root, "log_b") { "" }
        reopened.offer(entry("new"))
        reopened.drain()

        assertEquals(listOf("queued"), messages("log_a.txt"))
        assertEquals(listOf("remembered", "new"), messages("log_b.txt"))
    }

    @Test fun `entries logged while the file is being opened are written exactly once`() {
        val sink = LogFileSink(scope, capacity = 10_000, batchDelayMs = 60_000, history = RecentLogBuffer(10_000))
        sink.close()
        val producer = Thread { repeat(5_000) { index -> sink.offer(entry("entry-$index")) } }
        producer.start()
        sink.open(temporary.root, "log_a") { "" }
        producer.join()
        sink.drain()

        assertEquals((0 until 5_000).map { "entry-$it" }, messages("log_a.txt"))
    }

    @Test fun `cleared history is not written back when logging is turned on again`() {
        val sink = LogFileSink(scope, capacity = 16, batchDelayMs = 60_000, history = RecentLogBuffer(8))
        sink.close()
        sink.offer(entry("before clear"))
        assertTrue(sink.truncate())
        sink.open(temporary.root, "log_a") { "" }
        sink.offer(entry("after clear"))
        sink.drain()

        assertEquals(listOf("after clear"), messages("log_a.txt"))
    }

    @Test fun `an entry judged while the log is being cleared is checked against the new boundary`() {
        val sink = sink()
        sink.open(temporary.root, "log_a") { "" }
        var cleared = false
        sink.offerIf({ "old\n" }) { !cleared }
        cleared = true
        assertTrue(sink.truncate())
        sink.offerIf({ "old\n" }) { !cleared }
        sink.offer { "new\n" }
        sink.drain()

        assertEquals("new\n", File(temporary.root, "log_a.txt").readText())
    }

    @Test fun `one oversized entry is cut so a part stays within its limit`() {
        val sink = sink()
        sink.open(temporary.root, "log_a") { "" }
        sink.offer { "x".repeat(400_000) }
        sink.drain()

        val text = File(temporary.root, "log_a.txt").readText()
        assertTrue(text.endsWith("… (400000 chars)\n"))
        assertTrue(text.length < 270_000)
    }

    @Test fun `flushing before exit gives up on storage that never answers`() {
        val release = CountDownLatch(1)
        val stuck = sink()
        stuck.open(temporary.root, "log_a") { release.await(); "" }
        stuck.offer { "line\n" }

        val startedAt = System.nanoTime()
        flushWithin(timeoutMs = 100, sinks = listOf(stuck))
        val waitedMs = (System.nanoTime() - startedAt) / 1_000_000

        release.countDown()
        assertTrue("waited $waitedMs ms", waitedMs < 5_000)
    }

    private fun entry(message: String) = LogEntry.now(Log.INFO, "Test", message, null)

    private fun messages(name: String): List<String> =
        File(temporary.root, name).readLines().map { it.substringAfter("I/Test: ") }

    @Test fun `clearing drops queued entries and empties the current file`() {
        val sink = sink()
        sink.open(temporary.root, "log_a") { "" }
        sink.offer { "old\n" }
        sink.drain()
        sink.offer { "queued\n" }

        assertTrue(sink.truncate())
        sink.drain()

        assertEquals("", File(temporary.root, "log_a.txt").readText())
    }

    @Test fun `secrets are masked on the way to disk`() {
        val sink = sink()
        sink.open(temporary.root, "log_a") { "" }
        sink.offer { "MUSIC_U=0012ABCDEF\n" }
        sink.drain()

        assertEquals("MUSIC_U=<redacted>\n", File(temporary.root, "log_a.txt").readText())
    }

    @Test fun `pruning removes the oldest files and never the active one`() {
        val files = logFiles(count = 5, bytes = 100)
        val unrelated = File(temporary.root, "notes.json").apply { writeText("keep") }

        assertEquals(3, prune(active = files[0], activeFileBytes = 100, maxFiles = 2, maxTotalBytes = 10_000))

        assertEquals(listOf("log_1.txt", "log_5.txt", "notes.json"), temporary.root.list().orEmpty().sorted())
        assertTrue(unrelated.exists())
    }

    @Test fun `pruning leaves room for the active file to reach its limit`() {
        val files = logFiles(count = 5, bytes = 100)

        // 活动文件现在只有 100 字节，但之后会写到 250
        assertEquals(2, prune(active = files[4], activeFileBytes = 250, maxFiles = 10, maxTotalBytes = 450))

        assertEquals(listOf("log_3.txt", "log_4.txt", "log_5.txt"), temporary.root.list().orEmpty().sorted())
    }

    private fun logFiles(count: Int, bytes: Int): List<File> = (1..count).map { index ->
        File(temporary.root, "log_$index.txt").apply {
            writeText("x".repeat(bytes))
            setLastModified(1_000_000L * index)
        }
    }

    private fun prune(active: File, activeFileBytes: Long, maxFiles: Int, maxTotalBytes: Long) =
        pruneLogFiles(temporary.root, setOf(active), activeFileBytes, maxFiles, maxTotalBytes)
}
