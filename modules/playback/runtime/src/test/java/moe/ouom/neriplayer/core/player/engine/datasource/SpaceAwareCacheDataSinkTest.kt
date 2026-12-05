@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine.datasource

import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSpec
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SpaceAwareCacheDataSinkTest {
    private val spec = DataSpec.Builder().setUri(mockHttpUri("https://example.test/audio"))
        .setKey("audio").build()

    @Test
    fun `low space at open bypasses the delegate for the whole stream`() {
        var writable = false
        val delegate = RecordingSink()
        val sink = SpaceAwareCacheDataSink.Factory(DataSink.Factory { delegate }) { writable }.createDataSink()

        sink.open(spec)
        sink.write(byteArrayOf(1, 2), 0, 2)
        writable = true
        sink.write(byteArrayOf(3, 4), 0, 2)
        sink.close()
        sink.close()

        assertTrue(delegate.events.isEmpty())
        assertEquals(0, delegate.committed.size())
    }

    @Test
    fun `space exhaustion commits only the written prefix and later writes stay bypassed`() {
        var writable = true
        val delegate = RecordingSink()
        val sink = SpaceAwareCacheDataSink(delegate) { writable }
        sink.open(spec)
        sink.write(byteArrayOf(1, 2), 0, 2)
        writable = false

        sink.write(byteArrayOf(3, 4), 0, 2)
        assertArrayEquals(byteArrayOf(1, 2), delegate.committed.toByteArray())
        writable = true
        sink.write(byteArrayOf(5), 0, 1)
        sink.close()
        sink.close()

        assertEquals(listOf("open", "write:2", "close"), delegate.events)
        assertArrayEquals(byteArrayOf(1, 2), delegate.committed.toByteArray())
    }

    @Test
    fun `a later open can resume caching after a stream was bypassed`() {
        var writable = false
        val delegate = RecordingSink()
        val sink = SpaceAwareCacheDataSink(delegate) { writable }
        sink.open(spec)
        sink.write(byteArrayOf(1), 0, 1)
        sink.close()
        writable = true

        sink.open(spec)
        sink.write(byteArrayOf(2, 3), 0, 2)
        sink.close()

        assertEquals(listOf("open", "write:2", "close"), delegate.events)
        assertArrayEquals(byteArrayOf(2, 3), delegate.committed.toByteArray())
    }

    @Test
    fun `available space forwards the requested byte slice and closes only once`() {
        val delegate = RecordingSink()
        val sink = SpaceAwareCacheDataSink(delegate) { true }
        sink.open(spec)
        sink.write(byteArrayOf(1, 2, 3, 4), 1, 2)
        sink.close()
        sink.close()

        assertEquals(listOf("open", "write:2", "close"), delegate.events)
        assertArrayEquals(byteArrayOf(2, 3), delegate.committed.toByteArray())
    }

    @Test
    fun `an open failure is propagated and still permits delegate cleanup`() {
        val failure = IOException("cannot create cache file")
        val delegate = RecordingSink().apply { openFailure = failure }
        val sink = SpaceAwareCacheDataSink(delegate) { true }

        assertSame(failure, assertThrows(IOException::class.java) { sink.open(spec) })
        sink.close()
        sink.close()

        assertEquals(listOf("open", "close"), delegate.events)
    }

    @Test
    fun `a real write failure is propagated instead of being treated as low space`() {
        val failure = IOException("cache write failed")
        val delegate = RecordingSink().apply { writeFailure = failure }
        val sink = SpaceAwareCacheDataSink(delegate) { true }
        sink.open(spec)

        assertSame(failure, assertThrows(IOException::class.java) { sink.write(byteArrayOf(1), 0, 1) })
        sink.close()

        assertEquals(listOf("open", "write:1", "close"), delegate.events)
        assertEquals(0, delegate.committed.size())
    }

    @Test
    fun `a real close failure is propagated without closing the same delegate twice`() {
        val failure = IOException("cannot commit cache file")
        val delegate = RecordingSink().apply { closeFailure = failure }
        val sink = SpaceAwareCacheDataSink(delegate) { true }
        sink.open(spec)

        assertSame(failure, assertThrows(IOException::class.java) { sink.close() })
        sink.close()

        assertEquals(listOf("open", "close"), delegate.events)
    }

    @Test
    fun `a close failure while stopping low space writes remains visible and is not retried`() {
        var writable = true
        val failure = IOException("partial span commit failed")
        val delegate = RecordingSink().apply { closeFailure = failure }
        val sink = SpaceAwareCacheDataSink(delegate) { writable }
        sink.open(spec)
        sink.write(byteArrayOf(1), 0, 1)
        writable = false

        assertSame(failure, assertThrows(IOException::class.java) { sink.write(byteArrayOf(2), 0, 1) })
        sink.write(byteArrayOf(3), 0, 1)
        sink.close()

        assertEquals(listOf("open", "write:1", "close"), delegate.events)
    }

    @Test
    fun `reopening an active sink commits the earlier prefix before opening a new stream`() {
        val delegate = RecordingSink()
        val sink = SpaceAwareCacheDataSink(delegate) { true }
        sink.open(spec)
        sink.write(byteArrayOf(1, 2), 0, 2)
        sink.open(spec)
        sink.write(byteArrayOf(3), 0, 1)
        sink.close()

        assertEquals(listOf("open", "write:2", "close", "open", "write:1", "close"), delegate.events)
        assertArrayEquals(byteArrayOf(1, 2, 3), delegate.committed.toByteArray())
    }

    private class RecordingSink : DataSink {
        val events = mutableListOf<String>()
        val committed = ByteArrayOutputStream()
        var openFailure: IOException? = null
        var writeFailure: IOException? = null
        var closeFailure: IOException? = null
        private val staged = ByteArrayOutputStream()

        override fun open(dataSpec: DataSpec) {
            events += "open"
            staged.reset()
            openFailure?.let { throw it }
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            events += "write:$length"
            writeFailure?.let { throw it }
            staged.write(buffer, offset, length)
        }

        override fun close() {
            events += "close"
            closeFailure?.let { throw it }
            committed.write(staged.toByteArray())
            staged.reset()
        }
    }
}
