package moe.ouom.neriplayer.ui.screen.history.stats.report

import android.content.res.Resources
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsPeriod
import moe.ouom.neriplayer.data.stats.report.ListeningReportWindow
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.stats.report.ListeningReport
import moe.ouom.neriplayer.data.stats.report.ListeningReportRank

internal data class ReportSection(val title: String, val lines: List<String>)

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
            section.lines.forEachIndexed { i, line -> appendLine("${i + 1}. " + line.markdownText()) }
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
    fun count(id: Int, value: Long) = res.getQuantityString(id, value.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), value)
    fun rows(ranks: List<ListeningReportRank>) = ranks.map {
        val name = listOfNotNull(it.name, it.artist?.takeIf(String::isNotBlank)).joinToString(" — ")
        res.getString(R.string.report_rank_line, name, res.duration(it.listenMs), count(R.plurals.stats_play_count_value, it.playCount))
    }
    return ListeningReportDocument(
        title, "NeriPlayer-$title$date.md",
        buildList {
            add(if (dates == null) res.getString(R.string.stats_all_time) else res.getString(R.string.report_period, dates.start, dates.endInclusive))
            if (missingBreakdown) add(res.getString(R.string.report_old))
            if (trackCount > 0) {
                add(res.getString(R.string.report_summary, res.duration(listenMs), count(R.plurals.stats_play_count_value, playCount),
                    count(R.plurals.nowplaying_song_count_format, trackCount), count(R.plurals.report_active_days, activeDays)))
                tracks.firstOrNull()?.let { add(res.getString(R.string.report_favorite, it.name)) }
            } else if (!missingBreakdown) add(res.getString(R.string.stats_period_empty))
        },
        buildList {
            if (tracks.isNotEmpty()) add(ReportSection(res.getString(R.string.report_tracks), rows(tracks)))
            if (artists.isNotEmpty()) add(ReportSection(res.getString(R.string.report_artists), rows(artists)))
        }
    )
}

private fun Resources.duration(ms: Long): String {
    val seconds = ms / 1_000
    return when {
        seconds >= 3600 -> getString(R.string.stats_short_hour, seconds / 3600, seconds / 60 % 60)
        seconds >= 60 -> getString(R.string.stats_short_min, seconds / 60)
        else -> getString(R.string.stats_short_sec, seconds)
    }
}
