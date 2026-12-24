package moe.ouom.neriplayer.data.local.database.store.stats

import moe.ouom.neriplayer.data.model.sync.SyncPlaybackCounterShard
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsPeriod
import moe.ouom.neriplayer.data.stats.report.ListeningReportWindow
import moe.ouom.neriplayer.data.stats.report.ListeningReportPeriod
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.stats.toEntity
import moe.ouom.neriplayer.data.model.stats.PlaybackStatBucket
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsTimeRange
import moe.ouom.neriplayer.data.model.stats.TrackStat
import moe.ouom.neriplayer.data.stats.PlaybackStatsQuery
import moe.ouom.neriplayer.data.stats.PlaybackStatsSort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaybackStatsInsightsRoomTest {
    private val monday = Instant.parse("2026-11-16T12:00:00Z").toEpochMilli()
    private val day = 86_400_000L

    @Test
    fun rankingsUseAllMatchingTracksAndAFullRangeDenominatorRegardlessOfPageSize() = runTest {
        withRoom { db, store ->
            val solo = track(1, "Solo", "Netease", 500, monday)
            val duet = track(2, "Band / AC/DC / Band", "Album", 40, monday)
            val band = (3..107).map { track(it, "Band", "Album", 10, monday + day) }
            val nextWeek = track(108, "Other", "Other", 10_000, monday + 7 * day)
            val tracks = listOf(solo, duet, nextWeek) + band
            db.playbackStatsDao().upsertStats(tracks.map { it.toEntity() })
            db.playbackStatsDao().upsertBuckets(tracks.map { bucket(it).toEntity() })
            val query = PlaybackStatsQuery(sort = PlaybackStatsSort.RECENT, range = PlaybackStatsTimeRange(monday, monday + 2 * day))
            val insights = store.readInsights(query, 1)
            assertEquals(store.readSummary(query), insights.summary)
            assertEquals(107L, insights.summary.trackCount)
            assertEquals(1590L, insights.summary.totalListenMs)
            assertEquals(solo.identityKey, insights.topTrack?.identityKey)
            assertEquals(monday, insights.earliestListenAt)
            assertEquals(3L, insights.artistCount)
            assertEquals(1L, insights.albumCount)
            val artist = insights.artists.single()
            assertEquals("Band", artist.name)
            assertEquals(106L, artist.trackCount)
            assertEquals(1090L, artist.totalListenMs)
            assertEquals(1090.0 / 1590, artist.share, 1e-8)
            assertEquals(1090L, insights.albums.single().totalListenMs)
            assertEquals(listOf(540L, 1050L, 0L, 0L, 0L, 0L, 0L), insights.weekdayListenMs)
            assertEquals(2L, insights.activeDays)
            assertEquals(795L, insights.averageDailyListenMs)
            assertEquals(1590L / 107, insights.averageListenMsPerPlay)
            val nextPeriod = store.readInsights(query.copy(range = PlaybackStatsTimeRange(monday + 7 * day, monday + 8 * day)), 1)
            assertEquals("Other", nextPeriod.artists.single().name)
            assertEquals("Other", nextPeriod.albums.single().name)
            assertEquals(10_000L, nextPeriod.summary.totalListenMs)
        }
    }

    @Test
    fun legacyTotalsDoNotInventDatesForMultiDayRecordsAndRetainKnownSameDayHistory() = runTest {
        withRoom { db, store ->
            val single = track(1, "Singer", "Album", 10, monday)
            val span = track(2, "Singer", "Album", 100, monday).copy(lastPlayedAt = monday + 2 * day)
            val unknown = track(3, "Singer", "Album", 15, monday).copy(firstPlayedAt = 0)
            db.playbackStatsDao().upsertStats(listOf(single, span, unknown).map { it.toEntity() })
            val insights = store.readInsights(PlaybackStatsQuery(), 10)
            assertEquals(125L, insights.summary.totalListenMs)
            assertEquals(10L, insights.weekdayListenMs.first())
            assertEquals(1L, insights.activeDays)
            assertEquals(10L, insights.averageDailyListenMs)
            val between = store.readInsights(PlaybackStatsQuery(range = PlaybackStatsTimeRange(monday + day, monday + 2 * day)), 10)
            assertEquals(0L, between.summary.trackCount)
            assertNull(between.topTrack)
            assertNull(between.earliestListenAt)
        }
    }

    @Test
    fun dateRangeUsesRecordedBucketDurationForPartiallyDatedTracks() = runTest {
        withRoom { db, store ->
            val track = track(1, "Singer", "Record", 100, monday).copy(lastPlayedAt = monday + 3 * day)
            db.playbackStatsDao().upsertStats(listOf(track.toEntity()))
            db.playbackStatsDao().upsertBuckets(listOf(bucket(track).copy(totalListenMs = 20).toEntity()))
            val query = PlaybackStatsQuery(range = PlaybackStatsTimeRange(monday, monday + day))
            val insights = store.readInsights(query, 1)
            assertEquals(20L, insights.summary.totalListenMs)
            assertEquals(20L, insights.weekdayListenMs.first())
        }
    }

    @Test
    fun sameAlbumTitlesUseProviderAlbumIdsOrSeparatePrimaryArtists() = runTest {
        withRoom { db, store ->
            val tracks = listOf(
                track(1, "Artist A / Guest", "Greatest Hits", 100, monday),
                track(2, "Artist A", "Greatest Hits", 50, monday),
                track(3, "Artist B", "Greatest Hits", 60, monday),
                track(4, "Artist A", "Greatest Hits", 60, monday).copy(identityKey = "4|netease|", albumId = 99),
                track(5, "Artist B", "Greatest Hits", 80, monday).copy(identityKey = "5|netease|", albumId = 99),
                track(6, "Artist C", "Greatest Hits", 20, monday).copy(identityKey = "6|netease|", albumId = 98),
                track(7, "Artist A", "Greatest Hits", 30, monday).copy(mediaUri = "neri-server://profile/song/a", albumId = -98),
                track(8, "Artist B", "Greatest Hits", 20, monday).copy(mediaUri = "neri-server://profile/song/b", albumId = -98)
            )
            db.playbackStatsDao().upsertStats(tracks.map { it.toEntity() })
            val insights = store.readInsights(PlaybackStatsQuery(), 10)
            assertEquals(5L, insights.albumCount)
            assertEquals(listOf(150L, 140L, 60L, 50L, 20L), insights.albums.map { it.totalListenMs })
            assertEquals(listOf(2L, 2L, 1L, 2L, 1L), insights.albums.map { it.trackCount })
        }
    }

    @Test
    fun anAlbumWithoutArtistStaysWholeAfterTheAppLanguageChanged() = runTest {
        withRoom { db, store ->
            val tracks = listOf(
                track(1, "未知艺术家", "Demo", 30, monday),
                track(2, "不明なアーティスト", "Demo", 60, monday),
                track(3, "Unknown Artist", "Demo", 10, monday)
            )
            db.playbackStatsDao().upsertStats(tracks.map { it.toEntity() })
            val album = store.readInsights(PlaybackStatsQuery(), 10).albums.single()
            assertEquals(100L, album.totalListenMs)
            assertEquals(3L, album.trackCount)
        }
    }

    @Test
    fun weekdayAndSingleDayRanksUseTheRecordedCivilDateAcrossTheDateLine() = runTest {
        withRoom { db, store ->
            val dao = db.playbackStatsDao()
            // 基里蒂马蒂的周一和檀香山的周日共享同一个绝对午夜
            val dayStartAt = Instant.parse("2026-11-22T10:00:00Z").toEpochMilli()
            val t = track(1, "Singer", "Record", 100, dayStartAt)
            dao.upsertStats(listOf(t.toEntity()))
            dao.upsertBuckets(listOf(bucket(t).copy(recordedLocalDate = "2026-11-22", playCount = 2).toEntity()))
            val west = SyncPlaybackCounterShard("west", 0, 40, 1, dayStartAt + 1, dayStartAt + 10, "2026-11-22")
            val east = SyncPlaybackCounterShard("east", 0, 60, 1, dayStartAt + 20, dayStartAt + 30, "2026-11-23")
            dao.upsertDailyCounterShards(listOf(west, east).map { it.toDailyEntity(dayStartAt, t.identityKey) })
            val all = store.readInsights(PlaybackStatsQuery(), 1)
            assertEquals(listOf(60L, 0L, 0L, 0L, 0L, 0L, 40L), all.weekdayListenMs)
            assertEquals(2L, all.activeDays)

            val mondayStart = java.time.LocalDate.parse("2026-11-23").atStartOfDay(java.time.ZoneId.systemDefault())
                .toInstant().toEpochMilli()
            val query = PlaybackStatsQuery(range = PlaybackStatsTimeRange(mondayStart, mondayStart + day))
            val monday = store.readInsights(query, 1)
            assertEquals(60L, monday.summary.totalListenMs)
            assertEquals(60L, monday.artists.single().totalListenMs)
            assertEquals(listOf(60L, 0L, 0L, 0L, 0L, 0L, 0L), monday.weekdayListenMs)
            assertEquals(dayStartAt + 20, monday.earliestListenAt)
            assertEquals(1L, monday.activeDays)

            for ((day, listenMs) in listOf(LocalDate.parse("2026-11-22") to 40L, LocalDate.parse("2026-11-23") to 60L)) {
                val window = ListeningReportWindow(PlaybackStatsPeriod.DAY, day..day, ZoneOffset.UTC)
                val report = store.readListeningReport(window)
                assertEquals(listenMs, report.listenMs)
                assertEquals(day, report.rhythm.earliestTrackListenDate)
            }
        }
    }

    @Test
    fun reportsUseCalendarBoundariesAndDoNotAssignCrossMonthLegacyTotals() = runTest {
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.LocalDate.of(2026, 12, 2)
        val november = ListeningReportPeriod(2026, 11)
        assertEquals(java.time.LocalDate.of(2024, 2, 29), ListeningReportPeriod(2024, 2).dates(today).endInclusive)
        withRoom { db, store ->
            assertEquals(0L, store.readListeningReport(november.window(today, zone)).trackCount)
            val song = track(1, "Artist", "Album", 100, monday)
            val legacy = track(2, "Other", "Album", 500, monday).copy(firstPlayedAt = monday - 32 * day)
            db.playbackStatsDao().upsertStats(listOf(song, legacy).map { it.toEntity() })
            db.playbackStatsDao().upsertBuckets(listOf(bucket(song).toEntity()))
            val month = store.readListeningReport(november.window(today, zone))
            assertEquals(true, month.missingBreakdown)
            assertEquals(100L, month.listenMs)
            assertEquals("Song 1", month.tracks.single().name)
            assertEquals("Artist", month.artists.single().name)
            val year = store.readListeningReport(ListeningReportPeriod(2026).window(today, zone))
            assertEquals(today, year.window.dates?.endInclusive)
            assertEquals(600L, year.listenMs)
            assertEquals("Song 2", year.tracks.first().name)
            val listened = java.time.Instant.ofEpochMilli(monday).atZone(zone).toLocalDate()
            fun window(dates: ClosedRange<java.time.LocalDate>?) = ListeningReportWindow(PlaybackStatsPeriod.ALL, dates, zone)
            assertEquals(100L, store.readListeningReport(window(listened..listened)).listenMs)
            assertEquals(0L, store.readListeningReport(window(listened.plusDays(1)..today)).listenMs)
            assertEquals(600L, store.readListeningReport(window(null)).listenMs)
        }
    }

    @Test
    fun allTimeReportsDistinguishUndatedPlaysFromKnownActiveDays() = runTest {
        val all = ListeningReportWindow(PlaybackStatsPeriod.ALL, null, java.time.ZoneId.systemDefault())
        withRoom { db, store ->
            val known = track(1, "Artist", "Album", 100, monday)
            val undated = track(2, "Other", "Album", 0, monday).copy(firstPlayedAt = monday - 2 * day)
            val dao = db.playbackStatsDao()
            dao.upsertStats(listOf(undated.toEntity()))
            val legacyOnly = store.readListeningReport(all)
            assertEquals(1L, legacyOnly.playCount)
            assertEquals(0L, legacyOnly.activeDays)
            assertEquals(Instant.ofEpochMilli(undated.firstPlayedAt).atZone(all.zone).toLocalDate(),
                legacyOnly.rhythm.earliestTrackListenDate)
            assertEquals(true, legacyOnly.missingBreakdown)
            dao.upsertStats(listOf(known.toEntity()))
            val knownDate = Instant.ofEpochMilli(known.firstPlayedAt).atZone(all.zone).toLocalDate()
            dao.upsertBuckets(listOf(bucket(known).copy(recordedLocalDate = knownDate.toString()).toEntity()))
            val mixed = store.readListeningReport(all)
            assertEquals(legacyOnly.rhythm.earliestTrackListenDate, mixed.rhythm.earliestTrackListenDate)
            assertEquals(2L, mixed.playCount)
            assertEquals(1L, mixed.activeDays)
            assertEquals(true, mixed.missingBreakdown)
            dao.upsertStats(listOf(undated.copy(firstPlayedAt = monday).toEntity()))
            assertEquals(false, store.readListeningReport(all).missingBreakdown)
        }
    }

    private suspend fun withRoom(block: suspend (NeriUserDataDatabase, PlaybackStatsRoomStore) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java).build()
        try {
            block(database, PlaybackStatsRoomStore(database))
        } finally {
            database.close()
        }
    }

    private fun track(id: Int, artist: String, album: String, ms: Long, start: Long) =
        TrackStat(id.toLong(), "Song $id", artist, album, 0, null, 60_000, ms, 1, start, start,
            null, null, null, null, null, null, "k$id")

    private fun bucket(t: TrackStat) = PlaybackStatBucket(t.firstPlayedAt, t.id, t.name, t.artist, t.album,
        t.albumId, t.coverUrl, t.durationMs, t.totalListenMs, t.playCount, t.lastPlayedAt, t.firstPlayedAt,
        null, null, null, null, null, null, t.identityKey)
}
