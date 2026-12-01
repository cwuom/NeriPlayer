package moe.ouom.neriplayer.core.player.lan.relay

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanCompleteAudioSnapshotTest {
    @get:Rule val temporary = TemporaryFolder()

    @Before fun availableStorage() {
        ShadowStatFs.registerStats(temporary.root, 100_000, 90_000, 80_000)
    }

    @Test fun completeCopyPreservesBytesAcrossRelayAndCopyBufferBoundaries() = runBlocking {
        val bytes = ByteArray(4 * 1024 * 1024 + 337) { ((it * 31 + it / 173) % 251).toByte() }
        val directory = temporary.newFolder()
        var closed = false
        val progress = mutableListOf<Pair<Long, Long?>>()
        val upstream = object : ByteArrayInputStream(bytes) {
            override fun read(buffer: ByteArray, off: Int, len: Int): Int =
                super.read(buffer, off, minOf(len, 1009))
            override fun close() { closed = true; super.close() }
        }
        val relay = LanRelayWindow(bytes.size.toLong(), upstream) { at ->
            ByteArrayInputStream(bytes, at.toInt(), bytes.size - at.toInt())
        }
        val result = try {
            LanCompleteAudioSnapshot.create(directory, bytes.size.toLong(),
                { relay.open(0, null).stream }, relay::close,
                { received, total -> progress.add(received to total) })
        } finally { relay.close() }
        assertTrue(closed)
        assertEquals(bytes.size.toLong(), result.byteLength)
        assertArrayEquals(bytes, result.file.readBytes())
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(hash, result.sha256)
        assertEquals(bytes.size.toLong() to bytes.size.toLong(), progress.last())
        assertTrue(progress.zipWithNext().all { (before, after) -> before.first <= after.first })
        assertEquals(listOf(result.file), directory.listFiles()!!.toList())
        result.close()
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun unknownLengthIsResolvedOnlyAfterEofAndHasTheExactHash() = runBlocking {
        val directory = temporary.newFolder()
        val progress = mutableListOf<Pair<Long, Long?>>()
        val result = LanCompleteAudioSnapshot.create(directory, null, { "abc".byteInputStream() }, {},
            { received, total -> progress.add(received to total) })
        assertEquals(3L, result.byteLength)
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", result.sha256)
        assertEquals(3L to 3L, progress.last())
        result.close()
    }

    @Test fun shortLongEmptyAndFailedSourcesLeaveNoPublishedOrPartialFile() = runBlocking {
        for ((expected, bytes) in listOf(4L to "abc", 2L to "abc", null to "")) {
            val directory = temporary.newFolder()
            try {
                LanCompleteAudioSnapshot.create(directory, expected, { bytes.byteInputStream() }, {})
                fail("An incomplete source cannot be published")
            } catch (actual: IOException) {
                assertEquals(if (bytes.isEmpty()) "AUDIO_FORMAT" else "SOURCE_CHANGED", actual.message)
            }
            assertTrue(directory.listFiles()!!.isEmpty())
        }
        val directory = temporary.newFolder()
        try {
            LanCompleteAudioSnapshot.create(directory, null, {
                object : InputStream() {
                    override fun read(): Int = throw IOException("upstream failed")
                }
            }, {})
            fail("The broken source cannot be published")
        } catch (actual: IOException) { assertEquals("upstream failed", actual.message) }
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun oversizedDeclaredSourceIsRejectedBeforeReadingOrCreatingFiles() = runBlocking {
        val directory = temporary.newFolder()
        var opened = false
        try {
            LanCompleteAudioSnapshot.create(directory, 1024L * 1024 * 1024 + 1,
                { opened = true; "abc".byteInputStream() }, {})
            fail("Oversized audio cannot be copied")
        } catch (actual: IOException) { assertEquals("MEMORY_LIMIT", actual.message) }
        assertFalse(opened)
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun aCopyStopsBeforeUsingTheReservedDiskSpaceAndRemovesItsPartialFile() = runBlocking {
        val directory = temporary.newFolder()
        var reads = 0
        try {
            LanCompleteAudioSnapshot.create(directory, null, {
                object : InputStream() {
                    override fun read(): Int = 1
                    override fun read(buffer: ByteArray, off: Int, len: Int): Int {
                        reads++
                        buffer.fill(1, off, off + len)
                        return len
                    }
                }
            }, {}, availableBytes = { 16L * 1024 * 1024 })
            fail("Reserved disk space cannot be used")
        } catch (actual: IOException) { assertEquals("LOCAL_STORAGE", actual.message) }
        assertTrue(reads <= 1)
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun cancellationClosesTheOriginAndBlockedInputBeforeReturning() = runBlocking {
        val directory = temporary.newFolder()
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val originClosed = AtomicBoolean()
        val inputClosed = AtomicBoolean()
        val job = launch(Dispatchers.Default) {
            LanCompleteAudioSnapshot.create(directory, null, {
                object : InputStream() {
                    override fun read(): Int = error("bulk reads only")
                    override fun read(buffer: ByteArray, off: Int, len: Int): Int {
                        reading.countDown()
                        if (!release.await(5, TimeUnit.SECONDS)) throw IOException("read timeout")
                        throw IOException("source closed")
                    }
                    override fun close() { inputClosed.set(true); release.countDown() }
                }
            }, { originClosed.set(true); release.countDown() })
        }
        try {
            assertTrue(reading.await(3, TimeUnit.SECONDS))
            withTimeout(1000) { job.cancelAndJoin() }
            assertTrue(originClosed.get())
            assertTrue(inputClosed.get())
            assertTrue(directory.listFiles()!!.isEmpty())
        } finally {
            release.countDown()
            job.cancelAndJoin()
        }
    }
}
