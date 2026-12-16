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
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class LocalLibraryAutoRefreshTest {
    private val enabled = MutableStateFlow(true)
    private val mediaChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 64)
    private val recorded = mutableListOf<Pair<List<SongItem>, Boolean>>()
    private var refreshes = 0

    private fun TestScope.autoRefresh(recordScan: () -> Unit = {}) = LocalLibraryAutoRefresh(
        scope = backgroundScope,
        enabled = enabled,
        mediaChanges = mediaChanges,
        refresh = { refreshes++ },
        recordScan = { _, songs, imported ->
            recordScan()
            recorded += songs to imported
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
            recordScan = { _, _, _ -> }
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
    fun `finished and imported scans are recorded even when recording one fails`() = runTest {
        val songs = listOf(fileSong("$MUSIC/a.mp3"))
        var failures = 1
        val auto = autoRefresh { if (failures-- > 0) error("disk full") }

        auto.onScanCompleted(null, songs)
        runCurrent()
        auto.onScanCompleted(null, songs)
        auto.recordImport(null, songs)
        runCurrent()

        assertEquals(setOf(songs to false, songs to true), recorded.toSet())
        assertEquals(2, recorded.size)
    }

    @Test
    fun `an import goes on when its scan cannot be recorded`() = runTest {
        autoRefresh { throw IOException("disk full") }.recordImport(null, listOf(fileSong("$MUSIC/a.mp3")))

        assertEquals(emptyList<Pair<List<SongItem>, Boolean>>(), recorded)
    }
}
