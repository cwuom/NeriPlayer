package moe.ouom.neriplayer.kmp

import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsPeriod
import moe.ouom.neriplayer.data.stats.report.ListeningReportWindow
import moe.ouom.neriplayer.kmp.app.ListeningDataServer
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.ListeningStore
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.library.localDay
import moe.ouom.neriplayer.kmp.library.localDayStart
import moe.ouom.neriplayer.kmp.playback.ListeningSession

class ListeningDataServerTest {
    private val day = 86_400_000L
    private var time = localDayStart(20_000 * day + day / 2) + day / 2
    private val store = ListeningStore(LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher())) { time })

    private fun date() = LocalDate.ofEpochDay(localDay(time))

    @Test
    fun aReportOnlyCoversTheAskedDays() = runTest {
        val server = ListeningDataServer(backgroundScope, store)
        store.record(song("1"), 60_000, ListeningSession())
        time += 3 * day
        store.record(song("2"), 40_000, ListeningSession())
        val recent = server.read(ListeningReportWindow(PlaybackStatsPeriod.DAY, date()..date(), ZoneId.systemDefault()))
        assertEquals(40_000, recent.listenMs)
        assertEquals(listOf(song("2").title), recent.tracks.map { it.name })
        assertEquals(date(), recent.rhythm.earliestTrackListenDate)
        val all = server.read(ListeningReportWindow(PlaybackStatsPeriod.ALL, null, ZoneId.systemDefault()))
        assertEquals(100_000, all.listenMs)
        assertEquals(2, all.trackCount)
        assertEquals(date().minusDays(3), all.rhythm.earliestTrackListenDate)
    }

    @Test
    fun startingAgainMovesToTheNewAddress() = runTest {
        val server = ListeningDataServer(backgroundScope, store)
        val first = server.start(ListeningDataServer.LOOPBACK, 0) { "secret" }
        assertTrue(first.startsWith("http://127.0.0.1:") && first.endsWith("/mcp"))
        assertNotEquals(first, server.start(ListeningDataServer.LOOPBACK, 0) { "secret" })
        assertContains(server.clientConfig(first, "secret"), "Bearer secret")
        server.stop()
    }
}
