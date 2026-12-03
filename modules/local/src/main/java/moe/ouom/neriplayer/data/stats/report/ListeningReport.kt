package moe.ouom.neriplayer.data.stats.report

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsPeriod
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsTimeRange

data class ListeningReportPeriod(val year: Int, val month: Int? = null) {
    init {
        require(year in 1..9999 && (month == null || month in 1..12))
    }

    fun window(today: LocalDate, zone: ZoneId) = ListeningReportWindow(
        if (month == null) PlaybackStatsPeriod.YEAR else PlaybackStatsPeriod.MONTH, dates(today), zone
    )

    fun dates(today: LocalDate): ClosedRange<LocalDate> {
        val first = LocalDate.of(year, month ?: 1, 1)
        val last = if (month == null) first.withDayOfYear(first.lengthOfYear())
            else YearMonth.from(first).atEndOfMonth()
        return first..minOf(last, today)
    }
}

data class ListeningReportWindow(
    val period: PlaybackStatsPeriod,
    val dates: ClosedRange<LocalDate>?,
    val zone: ZoneId
) {
    init {
        require(if (dates == null) period == PlaybackStatsPeriod.ALL else !dates.isEmpty())
    }
}

fun ClosedRange<LocalDate>.toStatsTimeRange(zone: ZoneId) = PlaybackStatsTimeRange(
    startInclusive = start.atStartOfDay(zone).toInstant().toEpochMilli(),
    endExclusive = endInclusive.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
)

data class ListeningReportRank(
    val name: String,
    val listenMs: Long,
    val playCount: Long,
    val artist: String? = null
)

data class ListeningReportRhythm(
    val averagePerActiveDayMs: Long,
    val averagePerPlayMs: Long,
    val weekdayListenMs: List<Long>,
    val hourlyListenMs: List<Long>,
    val earliestTrackListenDate: LocalDate?
)

data class ListeningReport(
    val window: ListeningReportWindow,
    val listenMs: Long,
    val playCount: Long,
    val trackCount: Long,
    val activeDays: Long,
    val missingBreakdown: Boolean,
    val tracks: List<ListeningReportRank>,
    val artists: List<ListeningReportRank>,
    val rhythm: ListeningReportRhythm
) {
    val hasCompleteHourlyBreakdown: Boolean
        get() {
            // A saturated total cannot establish that every listen has hourly detail.
            if (listenMs == Long.MAX_VALUE) return false
            var remaining = listenMs
            for (hourMs in rhythm.hourlyListenMs) {
                if (hourMs !in 0L..remaining) return false
                remaining -= hourMs
            }
            return remaining == 0L
        }
}
