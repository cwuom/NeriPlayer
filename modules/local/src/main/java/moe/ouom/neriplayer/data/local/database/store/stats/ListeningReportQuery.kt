package moe.ouom.neriplayer.data.local.database.store.stats

import androidx.room.withTransaction
import java.time.LocalDate
import java.time.ZoneId
import moe.ouom.neriplayer.data.stats.PlaybackStatsQuery
import moe.ouom.neriplayer.data.stats.PlaybackStatsSort
import moe.ouom.neriplayer.data.stats.report.ListeningReport
import moe.ouom.neriplayer.data.stats.report.ListeningReportPeriod
import moe.ouom.neriplayer.data.stats.report.ListeningReportRank
import moe.ouom.neriplayer.data.stats.report.toStatsTimeRange

internal suspend fun PlaybackStatsRoomStore.readListeningReport(
    period: ListeningReportPeriod,
    today: LocalDate,
    zone: ZoneId
): ListeningReport {
    val dates = period.dates(today)
    require(!dates.isEmpty()) { "Future report period" }
    val query = PlaybackStatsQuery(sort = PlaybackStatsSort.LISTEN_TIME, range = dates.toStatsTimeRange(zone))
    return database.withTransaction {
        val insights = readInsights(query, 10)
        val tracks = readPage(query, null, 10).tracks
        ListeningReport(
            period = period, dates = dates, zone = zone,
            listenMs = insights.summary.totalListenMs, playCount = insights.summary.totalPlayCount,
            trackCount = insights.summary.trackCount, activeDays = insights.activeDays,
            missingBreakdown = insights.summary.usesLegacyBreakdown,
            tracks = tracks.map {
                ListeningReportRank(it.customName?.takeIf(String::isNotBlank) ?: it.name, it.totalListenMs,
                    it.playCount.toLong(), it.customArtist?.takeIf(String::isNotBlank) ?: it.artist)
            },
            artists = insights.artists.map { ListeningReportRank(it.name, it.totalListenMs, it.totalPlayCount) }
        )
    }
}
