@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine.datasource

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CacheReadTrafficDataSourceTest {
    private val spec = httpGet(mockHttpUri("file:///cache/audio.v3.exo"))

    @Test
    fun `cached bytes are reported before close after reaching the byte threshold`() {
        val recorded = mutableListOf<Long>()
        val source = CacheReadTrafficDataSource(ReadableSource(300_000), recorded::add)
        source.open(spec)

        assertEquals(262_143, source.read(ByteArray(262_143), 0, 262_143))
        assertTrue(recorded.isEmpty())
        assertEquals(1, source.read(ByteArray(1), 0, 1))
        assertEquals(listOf(262_144L), recorded)

        source.close()
        assertEquals(listOf(262_144L), recorded)
    }

    @Test
    fun `close reports only the unread accounting tail and repeated close never counts twice`() {
        val recorded = mutableListOf<Long>()
        val source = CacheReadTrafficDataSource(ReadableSource(300_000), recorded::add)
        source.open(spec)
        source.read(ByteArray(262_144), 0, 262_144)
        source.read(ByteArray(37_856), 0, 37_856)
        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(1), 0, 1))

        source.close()
        source.close()

        assertEquals(listOf(262_144L, 37_856L), recorded)
    }

    @Test
    fun `reopening reports the previous session tail before counting the next session`() {
        val recorded = mutableListOf<Long>()
        val source = CacheReadTrafficDataSource(ReadableSource(90), recorded::add)
        source.open(spec)
        source.read(ByteArray(40), 0, 40)
        source.open(spec)
        assertEquals(listOf(40L), recorded)

        source.read(ByteArray(50), 0, 50)
        source.close()

        assertEquals(listOf(40L, 50L), recorded)
    }

    @Test
    fun `failed close still reports the cached bytes already returned`() {
        val recorded = mutableListOf<Long>()
        val failure = IOException("cannot close cache file")
        val delegate = ReadableSource(120).apply { closeFailure = failure }
        val source = CacheReadTrafficDataSource(delegate, recorded::add)
        source.open(spec)
        source.read(ByteArray(64), 0, 64)

        assertSame(failure, assertThrows(IOException::class.java) { source.close() })
        assertSame(failure, assertThrows(IOException::class.java) { source.close() })
        assertEquals(listOf(64L), recorded)
    }

    @Test
    fun `failed reopen preserves the preceding session and never reports failed open bytes`() {
        val recorded = mutableListOf<Long>()
        val delegate = ReadableSource(90)
        val source = CacheReadTrafficDataSource(delegate, recorded::add)
        source.open(spec)
        source.read(ByteArray(40), 0, 40)
        val failure = IOException("cannot open cache file")
        delegate.openFailure = failure

        assertSame(failure, assertThrows(IOException::class.java) { source.open(spec) })
        source.close()

        assertEquals(listOf(40L), recorded)
    }

    @Test
    fun `failed read does not count bytes that were never returned`() {
        val recorded = mutableListOf<Long>()
        val delegate = ReadableSource(90)
        val source = CacheReadTrafficDataSource(delegate, recorded::add)
        source.open(spec)
        source.read(ByteArray(40), 0, 40)
        val failure = IOException("cannot read cache file")
        delegate.readFailure = failure

        assertSame(failure, assertThrows(IOException::class.java) { source.read(ByteArray(1), 0, 1) })
        source.close()

        assertEquals(listOf(40L), recorded)
    }

    @Test
    fun `close during a pending read still reports its returned bytes exactly once`() {
        val recorded = mutableListOf<Long>()
        val entered = CountDownLatch(1)
        val resumeRead = CountDownLatch(1)
        val delegate = ReadableSource(90).apply {
            beforeRead = {
                entered.countDown()
                check(resumeRead.await(5, TimeUnit.SECONDS))
            }
        }
        val source = CacheReadTrafficDataSource(delegate, recorded::add)
        val worker = Executors.newSingleThreadExecutor()
        try {
            source.open(spec)
            val read = worker.submit<Int> { source.read(ByteArray(40), 0, 40) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))

            source.close()
            resumeRead.countDown()

            assertEquals(40, read.get(5, TimeUnit.SECONDS))
            source.close()
            assertEquals(listOf(40L), recorded)
        } finally {
            resumeRead.countDown()
            worker.shutdownNow()
        }
    }

    @Test
    fun `closing a later session cannot double count a preceding pending read`() {
        val recorded = mutableListOf<Long>()
        val entered = CountDownLatch(1)
        val resumeRead = CountDownLatch(1)
        val delegate = ReadableSource(90).apply {
            beforeRead = {
                entered.countDown()
                check(resumeRead.await(5, TimeUnit.SECONDS))
            }
        }
        val source = CacheReadTrafficDataSource(delegate, recorded::add)
        val worker = Executors.newSingleThreadExecutor()
        try {
            source.open(spec)
            val read = worker.submit<Int> { source.read(ByteArray(40), 0, 40) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            source.close()
            source.open(spec)
            resumeRead.countDown()

            assertEquals(40, read.get(5, TimeUnit.SECONDS))
            delegate.beforeRead = null
            source.read(ByteArray(20), 0, 20)
            source.close()

            assertEquals(listOf(40L, 20L), recorded)
        } finally {
            resumeRead.countDown()
            worker.shutdownNow()
        }
    }

    private class ReadableSource(private val size: Int) : DataSource {
        var openFailure: IOException? = null
        var closeFailure: IOException? = null
        var readFailure: IOException? = null
        var beforeRead: (() -> Unit)? = null
        private var position = 0

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            openFailure?.let { throw it }
            position = 0
            return size.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            beforeRead?.invoke()
            readFailure?.let { throw it }
            if (length == 0) return 0
            if (position >= size) return C.RESULT_END_OF_INPUT
            val count = minOf(length, size - position)
            buffer.fill(0, offset, offset + count)
            position += count
            return count
        }

        override fun getUri(): Uri? = null

        override fun close() {
            closeFailure?.let { throw it }
        }
    }
}
