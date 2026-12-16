package moe.ouom.neriplayer.data.sync.host

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.sync.SyncResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SyncDiagnosticsTest {
    private val tag = "SyncUnit-${System.nanoTime()}"

    @Test
    fun `a finished sync logs its start result and duration`() = runTest {
        val expected = Result.success(SyncResult(success = true, message = "done", playlistsAdded = 2, songsRemoved = 3))

        assertEquals(expected, logged { expected })

        val lines = lines()
        assertEquals(3, lines.size)
        assertTrue(lines[0], lines[0].endsWith("Sync started"))
        assertTrue(lines[1], lines[1].contains("success=true, playlists=+2/~0/-0, songs=+0/-3, conflicts=0"))
        assertTrue(lines[2], lines[2].contains("Sync total: "))
    }

    @Test
    fun `a failed sync keeps its cause`() = runTest {
        val failure = Result.failure<SyncResult>(IOException("server unreachable"))

        assertEquals(failure, logged { failure })

        assertTrue(lines()[1], lines()[1].contains("Sync failed | IOException(server unreachable)"))
    }

    @Test
    fun `a cancelled sync still logs how long it ran`() = runTest {
        val cancellation = CancellationException("left the page")

        try {
            logged { throw cancellation }
            fail("cancellation must propagate")
        } catch (error: CancellationException) {
            assertSame(cancellation, error)
        }

        assertEquals(2, lines().size)
        assertTrue(lines()[1], lines()[1].contains("Sync total: "))
    }

    private suspend fun logged(sync: suspend () -> Result<SyncResult>): Result<SyncResult> =
        loggedSync(tag, { logSyncResult(tag, it) }, sync)

    private fun lines(): List<String> = NPLogger.recentLogs().lines().filter { it.contains(tag) }
}
