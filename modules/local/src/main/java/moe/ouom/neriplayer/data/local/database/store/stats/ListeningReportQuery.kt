package moe.ouom.neriplayer.data.local.database.store.stats

import java.time.Instant
import androidx.room.withTransaction
import moe.ouom.neriplayer.data.stats.PlaybackStatsQuery
import moe.ouom.neriplayer.data.stats.PlaybackStatsSort
import moe.ouom.neriplayer.data.stats.report.ListeningReport
import moe.ouom.neriplayer.data.stats.report.ListeningReportRhythm
import moe.ouom.neriplayer.data.stats.report.ListeningReportWindow
import moe.ouom.neriplayer.data.stats.report.ListeningReportRank
import moe.ouom.neriplayer.data.stats.report.toStatsTimeRange

internal suspend fun PlaybackStatsRoomStore.readListeningReport(
    window: ListeningReportWindow
): ListeningReport {
    val query = PlaybackStatsQuery(
        sort = PlaybackStatsSort.LISTEN_TIME, range = window.dates?.toStatsTimeRange(window.zone), rangeZone = window.zone
    )
    return database.withTransaction {
        val insights = readInsights(query, 10)
        val tracks = readPage(query, null, 10).tracks
        ListeningReport(
            window = window,
            listenMs = insights.summary.totalListenMs, playCount = insights.summary.totalPlayCount,
            trackCount = insights.summary.trackCount, activeDays = insights.activeDays,
            missingBreakdown = insights.summary.usesLegacyBreakdown || insights.hasUndatedActivity,
            tracks = tracks.map {
                ListeningReportRank(it.customName?.takeIf(String::isNotBlank) ?: it.name, it.totalListenMs,
                    it.playCount.toLong(), it.customArtist?.takeIf(String::isNotBlank) ?: it.artist)
            },
            artists = insights.artists.map { ListeningReportRank(it.name, it.totalListenMs, it.totalPlayCount) },
            rhythm = ListeningReportRhythm(
                averagePerActiveDayMs = insights.averageDailyListenMs,
                averagePerPlayMs = insights.averageListenMsPerPlay,
                weekdayListenMs = insights.weekdayListenMs,
                hourlyListenMs = readHourlyListening(query),
                earliestTrackListenDate = insights.earliestRecordedLocalDate
                    ?: insights.earliestListenAt?.let { Instant.ofEpochMilli(it).atZone(window.zone).toLocalDate() }
            )
        )
    }
}
