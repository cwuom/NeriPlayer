package moe.ouom.neriplayer.common.logging

import android.util.Log
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentLogBufferTest {
    @Test
    fun `only the newest entries are kept`() {
        val buffer = RecentLogBuffer(capacity = 2)
        listOf("one", "two", "three").forEach { buffer.add(entry(it)) }

        val text = buffer.render()

        assertFalse(text.contains("one"))
        assertTrue(text.indexOf("two") < text.indexOf("three"))
        buffer.clear()
        assertEquals("", buffer.render())
    }

    @Test
    fun `kept entries hold a short cause chain instead of the exception`() {
        val failure = IllegalStateException("outer", IllegalArgumentException("inner"))

        val compact = entry("save failed", failure).compact()

        assertNull(compact.throwable)
        assertTrue(compact.message, compact.message.startsWith("save failed | IllegalStateException(outer) @RecentLogBufferTest.kt:"))
        assertTrue(compact.message, compact.message.contains(" <- IllegalArgumentException(inner)"))
    }

    @Test
    fun `oversized messages are shortened with their original length`() {
        val compact = entry("x".repeat(5_000)).compact()

        assertTrue(compact.message.endsWith("… (5000 chars)"))
        assertTrue(compact.message.length < 1_100)
    }

    @Test
    fun `result helpers log failures but stay silent on cancellation`() {
        runCatching { error("broken") }.logFailure("Store") { "Save failed" }
        runCatching { error("missing") }.logFallback("Store") { "Cache unavailable" }
        runCatching { throw CancellationException("left") }.logFailure("Store") { "Never logged" }
        assertEquals(7, runCatching { 7 }.logFailure("Store") { "Never logged" }.getOrNull())

        val text = NPLogger.recentLogs()

        assertTrue(text, text.contains("Store: Save failed | IllegalStateException(broken)"))
        assertTrue(text, text.contains("Store: Cache unavailable: IllegalStateException(missing)"))
        assertFalse(text, text.contains("Never logged"))
    }

    private fun entry(message: String, failure: Throwable? = null) =
        LogEntry.now(Log.INFO, "Test", message, failure)
}
