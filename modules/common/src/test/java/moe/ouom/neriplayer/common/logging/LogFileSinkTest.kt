package moe.ouom.neriplayer.common.logging

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        val backlog = listOf(LogRecord { "remembered\n" })
        val queued = sink()
        queued.offer { "queued\n" }
        queued.open(temporary.root, "log_a", backlog) { "" }
        queued.drain()

        val reopened = sink()
        reopened.close()
        reopened.open(temporary.root, "log_b", backlog) { "" }
        reopened.offer { "new\n" }
        reopened.drain()

        assertEquals("queued\n", File(temporary.root, "log_a.txt").readText())
        assertEquals("remembered\nnew\n", File(temporary.root, "log_b.txt").readText())
    }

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
        val files = (1..5).map { index ->
            File(temporary.root, "log_$index.txt").apply {
                writeText("x".repeat(100))
                setLastModified(1_000_000L * index)
            }
        }
        val unrelated = File(temporary.root, "notes.json").apply { writeText("keep") }

        assertEquals(2, pruneLogFiles(temporary.root, keep = setOf(files[0]), maxFiles = 2, maxTotalBytes = 10_000))
        assertTrue(files[0].exists())
        assertFalse(files[1].exists())
        assertFalse(files[2].exists())

        assertEquals(1, pruneLogFiles(temporary.root, keep = setOf(files[0]), maxFiles = 10, maxTotalBytes = 100))
        assertTrue(files[4].exists())
        assertTrue(unrelated.exists())
    }
}
