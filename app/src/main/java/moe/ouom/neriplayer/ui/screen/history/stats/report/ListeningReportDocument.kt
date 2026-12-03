package moe.ouom.neriplayer.ui.screen.history.stats.report

import android.content.res.Resources
import android.icu.text.ListFormatter
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsPeriod
import moe.ouom.neriplayer.data.stats.report.ListeningReportWindow
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.stats.report.ListeningReport
import moe.ouom.neriplayer.data.stats.report.ListeningReportRank

internal data class ReportSection(val title: String, val lines: List<String>, val ranked: Boolean = true)

internal data class ListeningReportDocument(
    val title: String,
    val filename: String,
    val paragraphs: List<String>,
    val sections: List<ReportSection>
) {
    fun markdown(): String = buildString {
        appendLine("# " + title.markdownText())
        paragraphs.forEach { appendLine(); appendLine(it.markdownText()) }
        sections.forEach { section ->
            appendLine()
            appendLine("## " + section.title.markdownText())
            appendLine()
            section.lines.forEachIndexed { i, line ->
                val marker = if (section.ranked) "${i + 1}. " else "- "
                appendLine(marker + line.markdownText())
            }
        }
    }
}

private fun String.markdownText(): String = buildString {
    for (ch in this@markdownText) {
        when (ch) {
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '&' -> append("&amp;")
            else -> {
                if (ch in """\`*_{}[]()#+-.!|~""") append('\\')
                append(if (ch.isISOControl() || ch == '\u2028' || ch == '\u2029') ' ' else ch)
            }
        }
    }
}

internal val ListeningReportWindow.titleRes: Int get() = when (period) {
    PlaybackStatsPeriod.DAY -> R.string.report_day
    PlaybackStatsPeriod.WEEK -> R.string.report_week
    PlaybackStatsPeriod.MONTH -> R.string.report_month
    PlaybackStatsPeriod.YEAR -> R.string.report_year
    PlaybackStatsPeriod.ALL -> if (dates == null) R.string.report_all else R.string.report_range
}

internal fun ListeningReport.document(res: Resources): ListeningReportDocument {
    val title = res.getString(window.titleRes)
    val dates = window.dates
    val date = when {
        dates == null -> ""
        window.period == PlaybackStatsPeriod.MONTH -> "-${dates.start.toString().take(7)}"
        window.period == PlaybackStatsPeriod.YEAR -> "-${dates.start.year}"
        dates.start == dates.endInclusive -> "-${dates.start}"
        else -> "-${dates.start}_${dates.endInclusive}"
    }
    fun rows(ranks: List<ListeningReportRank>) = ranks.map {
        val name = listOfNotNull(it.name, it.artist?.takeIf(String::isNotBlank)).joinToString(" — ")
        res.getString(R.string.report_rank_line, name, res.duration(it.listenMs), res.count(R.plurals.stats_play_count_value, it.playCount))
    }
    return ListeningReportDocument(
        title, "NeriPlayer-$title$date.md",
        buildList {
            add(if (dates == null) res.getString(R.string.stats_all_time) else res.getString(R.string.report_period, dates.start, dates.endInclusive))
            if (missingBreakdown) add(res.getString(if (dates == null) R.string.report_old_all else R.string.report_old))
            if (trackCount > 0) {
                add(summaryText(res))
                tracks.firstOrNull()?.let { add(res.getString(R.string.report_favorite, it.name)) }
            } else if (!missingBreakdown) add(res.getString(R.string.stats_period_empty))
        },
        buildList {
            val rhythmLines = rhythmLines(res)
            if (rhythmLines.isNotEmpty()) add(ReportSection(res.getString(R.string.stats_rhythm), rhythmLines, ranked = false))
            if (tracks.isNotEmpty()) add(ReportSection(res.getString(R.string.report_tracks), rows(tracks)))
            if (artists.isNotEmpty()) add(ReportSection(res.getString(R.string.report_artists), rows(artists)))
        }
    )
}

private fun Resources.count(id: Int, value: Long): String =
    getQuantityString(id, value.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), value)

private fun ListeningReport.summaryText(res: Resources): String {
    val duration = res.duration(listenMs)
    val plays = res.count(R.plurals.stats_play_count_value, playCount)
    val tracks = res.count(R.plurals.nowplaying_song_count_format, trackCount)
    if (missingBreakdown && activeDays == 0L) return res.getString(R.string.report_summary_without_days, duration, plays, tracks)
    val days = res.count(R.plurals.report_active_days, activeDays)
    val knownDays = if (missingBreakdown) res.getString(R.string.report_at_least, days) else days
    return res.getString(R.string.report_summary, duration, plays, tracks, knownDays)
}

private fun ListeningReport.rhythmLines(res: Resources): List<String> = buildList {
    if (trackCount == 0L) return@buildList
    val locale = res.configuration.locales[0]
    if (activeDays > 0) {
        val label = if (missingBreakdown) R.string.report_active_day_average_partial else R.string.report_active_day_average
        add(res.getString(label, res.duration(rhythm.averagePerActiveDayMs)))
    }
    if (playCount > 0) add(res.getString(R.string.report_play_average, res.duration(rhythm.averagePerPlayMs)))
    fun peak(values: List<Long>, label: Int, format: (Int) -> String) {
        val highest = values.maxOrNull() ?: return
        if (highest == 0L) return
        val names = values.indices.filter { values[it] == highest }.map(format)
        add(res.getString(label, ListFormatter.getInstance(locale).format(names)))
    }
    val dates = window.dates
    if (dates == null || dates.start != dates.endInclusive) {
        val label = if (missingBreakdown) R.string.report_peak_weekdays_partial else R.string.report_peak_weekdays
        peak(rhythm.weekdayListenMs, label) { DayOfWeek.of(it + 1).getDisplayName(TextStyle.FULL, locale) }
    }
    val clock = DateTimeFormatter.ofPattern("HH:mm", locale)
    val hourLabel = if (hasCompleteHourlyBreakdown) R.string.report_peak_hours else R.string.report_peak_hours_partial
    peak(rhythm.hourlyListenMs, hourLabel) {
        val start = LocalTime.of(it, 0)
        "${start.format(clock)}–${start.plusHours(1).format(clock)}"
    }
    rhythm.earliestTrackListenDate?.let { add(res.getString(R.string.report_first_track_listen, it)) }
}

private fun Resources.duration(ms: Long): String {
    val seconds = ms / 1_000
    return when {
        seconds >= 3600 -> getString(R.string.stats_short_hour, seconds / 3600, seconds / 60 % 60)
        seconds >= 60 -> getString(R.string.stats_short_min, seconds / 60)
        else -> getString(R.string.stats_short_sec, seconds)
    }
}
