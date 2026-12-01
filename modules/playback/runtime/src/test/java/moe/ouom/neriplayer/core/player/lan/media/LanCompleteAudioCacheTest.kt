package moe.ouom.neriplayer.core.player.lan.media

import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class LanCompleteAudioCacheTest {
    @get:Rule val temporary = TemporaryFolder()
    private val cache = LanCompleteAudioCache()
    private val source = resource("abc")

    @Test fun theHostReusesItsPublishedSnapshotWithoutCopyingOrDeletingTheServersFile() = runTest {
        val server = LanMediaServer()
        val file = temporary.newFile().apply { writeText("abc") }
        var downloads = 0
        server.publishCompleteAudio(source.mediaId, file, source.mimeType)
        try {
            val borrowed = cache.obtain(source, { server.borrowCompleteAudio(source.mediaId) }) {
                downloads++
                temporary.newFile().apply { writeText("abc") }
            }
            assertEquals("host must not request the file from itself", 0, downloads)
            assertSame(file, borrowed)
            cache.clear()
            assertTrue("clearing playback releases the lease, the server still owns the snapshot", file.exists())
            server.retire(source.mediaId)
            assertFalse(file.exists())
        } finally { cache.clear(); server.stop() }
    }

    @Test fun repeatedSeeksAndNudgesReuseOneVerifiedCompleteFile() = runTest {
        var requests = 0
        val first = cache.obtain(source) { requests++; temporary.newFile().apply { writeText("abc") } }
        repeat(6) {
            assertSame(first, cache.obtain(source) { requests++; error("same audio must not download again") })
        }
        assertEquals(1, requests)
        cache.clear()
        assertFalse(first.exists())
    }

    @Test fun aMissingHostLeaseFallsBackWithoutStartingAFullDownload() = runTest {
        var acquisitions = 0
        assertNull(cache.borrow(source) { acquisitions++; null })
        assertEquals(1, acquisitions)
        cache.clear()
    }

    @Test fun repeatedLocalPreparationBorrowsOnlyOnceAndRetainsTheLeaseUntilClear() = runTest {
        val server = LanMediaServer()
        val file = temporary.newFile().apply { writeText("abc") }
        var acquisitions = 0
        server.publishCompleteAudio(source.mediaId, file, source.mimeType)
        try {
            repeat(6) {
                assertSame(file, cache.borrow(source) { acquisitions++; server.borrowCompleteAudio(source.mediaId) })
            }
            assertEquals(1, acquisitions)
            server.retire(source.mediaId)
            assertTrue(file.exists())
            cache.clear()
            assertFalse(file.exists())
        } finally { cache.clear(); server.stop() }
    }

    @Test fun missingOrReplacedFilesCannotBeAdvertisedAsPreparedAudio() = runTest {
        var requests = 0
        suspend fun load() = cache.obtain(source) { requests++; temporary.newFile().apply { writeText("abc") } }
        val first = load()
        first.writeText("short")
        val second = load()
        assertNotEquals(first, second)
        assertFalse(first.exists())
        assertEquals("abc", second.readText())
        assertEquals(2, requests)
        cache.clear()
    }

    @Test fun aDownloadFinishingAfterTheRoomWasClearedCannotRepopulateTheCache() = runTest {
        val gate = CompletableDeferred<Unit>()
        var late: File? = null
        val download = async {
            cache.obtain(source) {
                gate.await()
                temporary.newFile().apply { writeText("abc"); late = this }
            }
        }
        runCurrent()
        cache.clear()
        gate.complete(Unit)
        try { download.await(); fail("obsolete file was retained") }
        catch (_: CancellationException) { }
        assertFalse(requireNotNull(late).exists())
        val next = cache.obtain(source) { temporary.newFile().apply { writeText("abc") } }
        assertTrue(next.isFile)
        cache.clear()
    }

    private fun resource(bytes: String) = LanStreamResource(
        "12345678-1234-1234-1234-123456789abc", "audio/mpeg", bytes.length.toLong(),
        sha256 = MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()).joinToString("") { "%02x".format(it) }
    )
}
