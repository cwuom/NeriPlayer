package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.ListeningOrder
import moe.ouom.neriplayer.kmp.library.ListeningRange
import moe.ouom.neriplayer.kmp.library.ListeningStore
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.library.dayOfDate
import moe.ouom.neriplayer.kmp.library.localDate
import moe.ouom.neriplayer.kmp.library.localDay
import moe.ouom.neriplayer.kmp.library.localDayStart
import moe.ouom.neriplayer.kmp.library.localHours
import moe.ouom.neriplayer.kmp.model.ArtistRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.playback.ListeningSession

class ListeningStoreTest {
    private val day = 86_400_000L
    /** 当地某天的中午，离零点够远 */
    private var time = localDayStart(20_000 * day + day / 2) + day / 2
    private val context = LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher())) { time }
    private val library = LibraryStore(context)
    private val store = ListeningStore(context)

    private fun recent(days: Int) = localDay(time).let { ListeningRange(it - days + 1, it) }

    @Test
    fun playCountsOnceAfterThirtySeconds() = runTest {
        val session = ListeningSession()
        store.record(song("1"), 20_000, session)
        assertEquals(0, store.report(null, 10).playCount)
        repeat(4) { store.record(song("1"), 30_000, session) }
        val report = store.report(null, 10)
        assertEquals(1, report.playCount, "同一次播放只算一次")
        assertEquals(140_000, report.totalMs)
        store.record(song("1"), 30_000, ListeningSession())
        assertEquals(2, store.report(null, 10).playCount)
    }

    @Test
    fun shortSongsCountWhenTheTotalCompletesAnotherPass() = runTest {
        val jingle = song("9", durationMs = 12_000)
        store.record(jingle, 12_000, ListeningSession())
        assertEquals(0, store.report(null, 10).playCount, "第一次听还没满 30 秒")
        store.record(jingle, 12_000, ListeningSession())
        assertEquals(1, store.report(null, 10).playCount)
        store.record(jingle, 5_000, ListeningSession())
        assertEquals(1, store.report(null, 10).playCount)
    }

    @Test
    fun listeningAcrossMidnightIsSplitBetweenDays() = runTest {
        time = localDayStart(time) + 10_000
        store.record(song("1"), 40_000, ListeningSession())
        val report = store.report(recent(7), 10)
        assertEquals(listOf(30_000L, 10_000L), report.days.takeLast(2).map { it.heardMs })
        assertEquals(30_000, report.hours[23])
        assertEquals(10_000, report.hours[0])
        assertEquals(1, report.playCount)
    }

    @Test
    fun reportCoversRankingsStreaksAndAverages() = runTest {
        val duet = song("1").copy(artists = listOf(ArtistRef("6", "甲"), ArtistRef("7", "乙")), album = "合辑")
        val synced = song("2").copy(artist = "AC/DC / 乙", artists = emptyList(), album = "合辑")
        store.record(duet, 60_000, ListeningSession())
        time += day
        store.record(duet, 30_000, ListeningSession())
        store.record(synced, 50_000, ListeningSession())
        time += day
        library.removeOrphans()
        val report = store.report(recent(7), limit = 10)
        assertEquals(140_000, report.totalMs)
        assertEquals(3, report.playCount)
        assertEquals(2, report.streakDays, "今天还没听，连续天数从昨天算")
        assertEquals(2, report.activeDays)
        assertEquals(70_000, report.averageDayMs)
        assertEquals(listOf(60_000L, 80_000L, 0L), report.days.takeLast(3).map { it.heardMs })
        assertEquals(listOf("1", "2"), report.songs.map { it.song.id })
        assertEquals(listOf("乙" to 140_000L, "甲" to 90_000L, "AC/DC" to 50_000L), report.artists.map { it.name to it.heardMs })
        assertEquals(2, report.albumCount, "同名专辑按歌手分开")
        assertEquals(140_000, report.weekdays.sum())
        assertEquals(140_000, report.hours[12] + report.hours[11])
        assertEquals(80_000, store.report(recent(2), limit = 10).totalMs)
        store.clear()
        assertEquals(0, store.report(null, limit = 10).totalMs)
    }

    @Test
    fun pastDaysCanBeLookedUpAlone() = runTest {
        store.record(song("old"), 60_000, ListeningSession())
        val first = localDay(time)
        time += 3 * day
        store.record(song("new"), 90_000, ListeningSession())
        val report = store.report(ListeningRange(first, first + 1), 10)
        assertEquals(listOf("old"), report.songs.map { it.song.id })
        assertEquals(listOf(60_000L, 0L), report.days.map { it.heardMs })
        assertEquals(60_000, report.hours.sum())
    }

    @Test
    fun rankingsFollowTheChosenOrder() = runTest {
        store.record(song("first"), 60_000, ListeningSession())
        time += day
        repeat(3) { store.record(song("often"), 40_000, ListeningSession()) }
        store.record(song("long"), 200_000, ListeningSession())
        time += day
        store.record(song("first"), 10_000, ListeningSession())
        suspend fun order(by: ListeningOrder, range: ListeningRange? = null) = store.report(range, 10, by).songs.map { it.song.id }
        assertEquals(listOf("long", "often", "first"), order(ListeningOrder.TIME))
        assertEquals("often", order(ListeningOrder.PLAYS).first())
        assertEquals("first", order(ListeningOrder.RECENT).first())
        assertEquals("first", order(ListeningOrder.FIRST).first())
        assertEquals("first", order(ListeningOrder.FIRST, recent(2)).last(), "这两天里它是最后才听到的")
    }

    /** 本地文件删掉后不再上榜，听过的时长还在，几个时间范围要对得上 */
    @Test
    fun deletedLocalFilesStillCountInEveryRange() = runTest {
        store.record(song("mp3", platform = Platform.LOCAL), 60_000, ListeningSession())
        store.record(song("1"), 40_000, ListeningSession())
        for (range in listOf(null, recent(30))) {
            val report = store.report(range, 10)
            assertEquals(100_000L to 2, report.totalMs to report.playCount, "$range")
            assertEquals(listOf("1"), report.songs.map { it.song.id })
        }
    }

    @Test
    fun placeholderNamesStayOutOfTheRankings() = runTest {
        store.record(song("1").copy(artist = "未知艺术家", album = "未知专辑"), 60_000, ListeningSession())
        store.record(song("2").copy(artist = "Unknown Artist", album = "Local Files"), 60_000, ListeningSession())
        store.record(song("3").copy(artist = "甲", album = "正经专辑"), 60_000, ListeningSession())
        val report = store.report(null, 10)
        assertEquals(listOf("甲"), report.artists.map { it.name })
        assertEquals(listOf("正经专辑"), report.albums.map { it.name })
        assertEquals(3, report.songs.size, "歌曲榜不受影响")
    }

    @Test
    fun hotSongsNeedEnoughListening() = runTest {
        repeat(3) { store.record(song("often"), 60_000, ListeningSession()) }
        store.record(song("long"), 400_000, ListeningSession())
        store.record(song("once"), 40_000, ListeningSession())
        assertEquals(listOf("often", "long"), store.hotSongs(7, 150_000).map { it.song.id })
    }

    @Test
    fun playlistPlaysOnlyCountSongsThatBelongToIt() = runTest {
        val id = library.createPlaylist("通勤")
        library.addToPlaylist(id, listOf(song("1")))
        store.record(song("1"), 30_000, ListeningSession(id))
        store.record(song("1"), 20_000, ListeningSession(id))
        store.record(song("2"), 30_000, ListeningSession(id))
        store.record(song("1"), 30_000, ListeningSession())
        assertEquals(1, library.playlists().single { it.id == id }.playCount)
    }

    @Test
    fun datesMatchTheCalendar() {
        for ((number, text) in mapOf(0L to "1970-01-01", 19_782L to "2024-02-29", 20_819L to "2027-01-01", 11_016L to "2000-02-29")) {
            assertEquals(text, localDate(number))
            assertEquals(number, dayOfDate(text))
        }
        val hours = localHours(time - 90 * 60_000, time + 60_000)
        assertEquals(91 * 60_000L, hours.sumOf { it.durationMs })
        assertTrue(hours.all { it.startsAt <= time })
        assertEquals(localDay(time), localDay(localDayStart(time)))
        assertTrue(localDay(localDayStart(time) - 1) < localDay(time))
    }
}
