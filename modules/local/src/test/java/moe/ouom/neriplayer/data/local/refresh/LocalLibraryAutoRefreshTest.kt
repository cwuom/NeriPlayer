package moe.ouom.neriplayer.data.local.refresh

import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.refresh.LocalLibraryAutoRefresh.Companion.MEDIA_CHANGE_DEBOUNCE
import moe.ouom.neriplayer.data.local.refresh.LocalLibraryAutoRefresh.Companion.MIN_REFRESH_INTERVAL
import moe.ouom.neriplayer.data.local.refresh.LocalLibraryAutoRefresh.Companion.REQUEST_DEBOUNCE
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongAddResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class LocalLibraryAutoRefreshTest {
    private val enabled = MutableStateFlow(true)
    private val mediaChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 64)
    private val recorded = mutableListOf<List<SongItem>>()
    private val forgotten = mutableListOf<String>()
    private var refreshes = 0

    private fun TestScope.autoRefresh(recordScan: () -> Unit = {}) = LocalLibraryAutoRefresh(
        scope = backgroundScope,
        enabled = enabled,
        mediaChanges = mediaChanges,
        refresh = { refreshes++ },
        recordScan = { _, songs ->
            recordScan()
            recorded += songs
        },
        scanImport = { _, _, _, import -> import() },
        folderRemoval = { directory ->
            forgotten += directory
            suspend { forgotten -= directory }
        }
    )

    private fun TestScope.settle(auto: LocalLibraryAutoRefresh) {
        auto.start()
        advanceTimeBy(REQUEST_DEBOUNCE + MIN_REFRESH_INTERVAL + 1.seconds)
        refreshes = 0
    }

    @Test
    fun `starting refreshes once`() = runTest {
        autoRefresh().start()

        advanceTimeBy(1.seconds)
        assertEquals(1, refreshes)
        advanceTimeBy(120.seconds)
        assertEquals(1, refreshes)
    }

    @Test
    fun `nothing runs while the setting is off`() = runTest {
        enabled.value = false
        val auto = autoRefresh()
        auto.start()
        auto.requestRefresh()
        mediaChanges.tryEmit(Unit)
        advanceTimeBy(60.seconds)
        assertEquals(0, refreshes)

        enabled.value = true
        advanceTimeBy(1.seconds)
        assertEquals(1, refreshes)

        enabled.value = false
        runCurrent()
        mediaChanges.tryEmit(Unit)
        advanceTimeBy(60.seconds)
        assertEquals(1, refreshes)
    }

    @Test
    fun `a burst of media changes refreshes once after it calms down`() = runTest {
        settle(autoRefresh())

        repeat(20) {
            mediaChanges.tryEmit(Unit)
            advanceTimeBy(500.milliseconds)
        }
        assertEquals(0, refreshes)
        advanceTimeBy(MEDIA_CHANGE_DEBOUNCE)
        assertEquals(1, refreshes)
        advanceTimeBy(60.seconds)
        assertEquals(1, refreshes)
    }

    @Test
    fun `changes during the pause between refreshes are merged into one`() = runTest {
        settle(autoRefresh())
        mediaChanges.tryEmit(Unit)
        advanceTimeBy(MEDIA_CHANGE_DEBOUNCE + 100.milliseconds)
        assertEquals(1, refreshes)

        repeat(3) {
            mediaChanges.tryEmit(Unit)
            advanceTimeBy(MEDIA_CHANGE_DEBOUNCE + 100.milliseconds)
        }
        assertEquals(1, refreshes)
        advanceTimeBy(MIN_REFRESH_INTERVAL)
        assertEquals(2, refreshes)
        advanceTimeBy(60.seconds)
        assertEquals(2, refreshes)
    }

    @Test
    fun `a failed refresh or observer leaves later triggers working`() = runTest {
        var attempts = 0
        val auto = LocalLibraryAutoRefresh(
            scope = backgroundScope,
            enabled = enabled,
            mediaChanges = flow { throw SecurityException("no provider") },
            refresh = { if (attempts++ == 0) throw IOException("disk full") },
            recordScan = { _, _ -> },
            scanImport = { _, _, _, import -> import() }
        )
        auto.start()
        advanceTimeBy(MIN_REFRESH_INTERVAL + 1.seconds)
        auto.requestRefresh()
        advanceTimeBy(1.seconds)

        assertEquals(2, attempts)
    }

    @Test
    fun `opening the library refreshes promptly`() = runTest {
        val auto = autoRefresh()
        settle(auto)

        auto.requestRefresh()
        advanceTimeBy(REQUEST_DEBOUNCE + 100.milliseconds)

        assertEquals(1, refreshes)
    }

    @Test
    fun `finished scans are recorded even after recording one failed`() = runTest {
        val songs = listOf(fileSong("$MUSIC/a.mp3"))
        var failures = 1
        val auto = autoRefresh { if (failures-- > 0) error("disk full") }

        auto.onScanCompleted(null, songs)
        runCurrent()
        auto.onScanCompleted(null, songs)
        runCurrent()

        assertEquals(listOf(songs), recorded)
    }

    @Test
    fun `an import returns what it added`() = runTest {
        val added = LocalPlaylistSongAddResult(listOf(fileSong("$MUSIC/a.mp3")))

        assertEquals(added, autoRefresh().importScan(null, added.addedSongs, added.addedSongs) { added })
    }

    @Test
    fun `forgetting a folder can be undone`() = runTest {
        val undo = autoRefresh().forgetFolder("/storage/emulated/0/Music")
        assertEquals(listOf("/storage/emulated/0/Music"), forgotten)

        undo()

        assertTrue(forgotten.isEmpty())
    }
}
