package moe.ouom.neriplayer.data.stats.history

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.stats.toEntity
import moe.ouom.neriplayer.data.local.database.store.stats.PlaybackStatsRoomStore
import moe.ouom.neriplayer.data.model.stats.PlaybackStatBucket
import moe.ouom.neriplayer.data.model.stats.TrackStat
import moe.ouom.neriplayer.data.stats.PlaybackStatsQuery
import moe.ouom.neriplayer.data.stats.PlaybackStatsSort
import moe.ouom.neriplayer.data.stats.report.toStatsTimeRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaybackHistoryReaderTest {
    private val zone = ZoneId.systemDefault()
    private val monday = LocalDate.parse("2026-11-16")
    private val everything = PlaybackHistorySlice(0, 100)

    @Test
    fun `records are one song on one day with the latest first`() = withReader { reader, database ->
        val often = track(1, "A", 300, 3, from = monday, to = monday.plusDays(1))
        val once = track(2, "B", 50, 1, from = monday, to = monday)
        database.store(
            listOf(often, once),
            listOf(bucket(often, monday, 100, 1), bucket(often, monday.plusDays(1), 200, 2), bucket(once, monday, 50, 1))
        )

        val records = reader.records(PlaybackStatsQuery(), everything)
        assertEquals(
            listOf("2026-11-17 Song 1 200 2", "2026-11-16 Song 1 100 1", "2026-11-16 Song 2 50 1"),
            records.map { "${it.day} ${it.track.name} ${it.listenMs} ${it.playCount}" }
        )
        assertEquals("the totals of the song stay available", 300L, records.first().track.totalListenMs)
        assertEquals(records.drop(1).take(1), reader.records(PlaybackStatsQuery(), PlaybackHistorySlice(1, 1)))
        assertEquals(listOf("2026-11-16", "2026-11-16"), reader.records(on(monday, monday), everything).map { it.day })
    }

    @Test
    fun `days add up the songs of that day`() = withReader { reader, database ->
        val first = track(1, "A", 100, 1, from = monday, to = monday)
        val second = track(2, "B", 50, 4, from = monday, to = monday)
        database.store(listOf(first, second), listOf(bucket(first, monday, 100, 1), bucket(second, monday, 50, 4)))

        assertEquals(listOf(PlaybackDay("2026-11-16", 2, 150, 5)), reader.days(PlaybackStatsQuery(), everything))
        assertEquals(emptyList<PlaybackDay>(), reader.days(on(monday.plusDays(1), monday.plusDays(9)), everything))
    }

    @Test
    fun `old statistics only become a record when their day is certain`() = withReader { reader, database ->
        val sameDay = track(1, "A", 10, 1, from = monday, to = monday)
        val spread = track(2, "A", 100, 5, from = monday, to = monday.plusDays(3))
        database.store(listOf(sameDay, spread), emptyList())

        assertEquals(listOf("Song 1"), reader.records(PlaybackStatsQuery(), everything).map { it.track.name })
        assertEquals(listOf(10L), reader.days(PlaybackStatsQuery(), everything).map { it.listenMs })
        assertEquals("all songs are still listed", 2, reader.tracks(PlaybackStatsQuery(), everything).size)
    }

    @Test
    fun `songs come in the order that was asked for`() = withReader { reader, database ->
        val played = track(1, "A", 10, 9, from = monday, to = monday)
        val long = track(2, "B", 900, 1, from = monday.plusDays(1), to = monday.plusDays(1))
        val recent = track(3, "C", 20, 2, from = monday.plusDays(2), to = monday.plusDays(2))
        database.store(listOf(played, long, recent), emptyList())
        suspend fun order(sort: PlaybackStatsSort) = reader.tracks(PlaybackStatsQuery(sort = sort), everything).map { it.id }

        assertEquals(listOf(1L, 3L, 2L), order(PlaybackStatsSort.PLAY_COUNT))
        assertEquals(listOf(2L, 3L, 1L), order(PlaybackStatsSort.LISTEN_TIME))
        assertEquals(listOf(3L, 2L, 1L), order(PlaybackStatsSort.RECENT))
        assertEquals(listOf(1L, 2L, 3L), order(PlaybackStatsSort.FIRST_PLAYED))
        assertEquals(listOf(3L), reader.tracks(PlaybackStatsQuery(), PlaybackHistorySlice(1, 1)).map { it.id })
        database.store(listOf(track(4, "D", 1, 1, from = monday, to = monday).copy(firstPlayedAt = 0L)), emptyList())
        assertEquals("the unknown start comes last", 4L, order(PlaybackStatsSort.FIRST_PLAYED).last())
    }

    @Test
    fun `artists and albums are ranked page by page`() = withReader { reader, database ->
        val tracks = listOf(
            track(1, "A / B", 10, 9, from = monday, to = monday), track(2, "B", 500, 1, from = monday, to = monday),
            track(3, "C", 100, 2, from = monday, to = monday)
        )
        database.store(tracks, emptyList())
        val byPlays = PlaybackStatsQuery(sort = PlaybackStatsSort.PLAY_COUNT)
        val byTime = PlaybackStatsQuery(sort = PlaybackStatsSort.LISTEN_TIME)

        assertEquals(listOf("B" to 10L, "A" to 9L, "C" to 2L), reader.artists(byPlays, everything).map { it.name to it.totalPlayCount })
        assertEquals(listOf("B", "C", "A"), reader.artists(byTime, everything).map { it.name })
        assertEquals(listOf("C"), reader.artists(byTime, PlaybackHistorySlice(1, 1)).map { it.name })
        assertEquals(3, reader.albums(byTime, everything).size)
    }

    @Test
    fun `artists and albums can be sorted by when they were played`() = withReader { reader, database ->
        val old = track(1, "A", 900, 9, from = monday, to = monday.plusDays(1))
        val back = track(2, "B", 100, 1, from = monday.plusDays(1), to = monday.plusDays(4))
        val new = track(3, "C", 500, 5, from = monday.plusDays(3), to = monday.plusDays(3))
        val early = track(4, "C", 10, 1, from = monday.minusDays(1), to = monday.minusDays(1))
        val undated = track(5, "D", 700, 7, from = monday, to = monday.plusDays(2)).copy(firstPlayedAt = 0L)
        database.store(listOf(old, back, new, early, undated), listOf(bucket(back, monday.plusDays(4), 100, 1), bucket(new, monday.plusDays(3), 500, 5)))
        val recent = PlaybackStatsQuery(sort = PlaybackStatsSort.RECENT)
        val first = PlaybackStatsQuery(sort = PlaybackStatsSort.FIRST_PLAYED)

        assertEquals(listOf("B", "C", "D", "A"), reader.artists(recent, everything).map { it.name })
        assertEquals("the unknown start comes last", listOf("C", "A", "B", "D"), reader.artists(first, everything).map { it.name })
        assertEquals(listOf("Album 2", "Album 3", "Album 5", "Album 1", "Album 4"), reader.albums(recent, everything).map { it.name })
        assertEquals(listOf("Album 4", "Album 1", "Album 2", "Album 3", "Album 5"), reader.albums(first, everything).map { it.name })
        assertEquals("a page is cut from the same order", listOf("C", "D"), reader.artists(recent, PlaybackHistorySlice(1, 2)).map { it.name })
        val lately = on(monday.plusDays(3), monday.plusDays(4)).copy(sort = PlaybackStatsSort.FIRST_PLAYED)
        assertEquals("only what happened in these days counts", listOf("C", "B"), reader.artists(lately, everything).map { it.name })
    }

    @Test
    fun `nothing is read before the statistics are ready`(): Unit = runTest {
        val database = Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java).build()
        try {
            val reader = PlaybackHistoryReader(PlaybackStatsRoomStore(database)) { throw IOException("not ready") }
            val failure = runCatching { reader.days(PlaybackStatsQuery(), everything) }.exceptionOrNull()
            assertTrue(failure is IOException)
        } finally {
            database.close()
        }
        assertThrows(IllegalArgumentException::class.java) { PlaybackHistorySlice(0, PlaybackHistorySlice.MAX_ROWS + 1) }
        assertThrows(IllegalArgumentException::class.java) { PlaybackHistorySlice(-1, 1) }
    }

    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun withReader(block: suspend (PlaybackHistoryReader, NeriUserDataDatabase) -> Unit): Unit = runTest {
        val database = Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java).build()
        try {
            block(PlaybackHistoryReader(PlaybackStatsRoomStore(database)) {}, database)
        } finally {
            database.close()
        }
    }

    private suspend fun NeriUserDataDatabase.store(tracks: List<TrackStat>, buckets: List<PlaybackStatBucket>) {
        playbackStatsDao().upsertStats(tracks.map { it.toEntity() })
        playbackStatsDao().upsertBuckets(buckets.map { it.toEntity() })
    }

    private fun on(from: LocalDate, to: LocalDate) = PlaybackStatsQuery(range = (from..to).toStatsTimeRange(zone), rangeZone = zone)

    private fun LocalDate.noon(): Long = atTime(12, 0).atZone(zone).toInstant().toEpochMilli()

    private fun track(id: Int, artist: String, ms: Long, plays: Int, from: LocalDate, to: LocalDate) = TrackStat(
        id.toLong(), "Song $id", artist, "Album $id", 0, null, 60_000, ms, plays, to.noon() + id, from.noon() + id,
        null, null, null, null, null, null, "k$id"
    )

    private fun bucket(track: TrackStat, day: LocalDate, ms: Long, plays: Int) = PlaybackStatBucket(
        Instant.from(day.atStartOfDay(zone)).toEpochMilli(), track.id, track.name, track.artist, track.album, track.albumId,
        track.coverUrl, track.durationMs, ms, plays, day.noon() + 100 - track.id, day.noon(),
        null, null, null, null, null, null, track.identityKey
    )
}
