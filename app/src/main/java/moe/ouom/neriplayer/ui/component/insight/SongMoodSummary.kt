package moe.ouom.neriplayer.ui.component.insight

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import moe.ouom.neriplayer.data.model.insight.TrackInsight
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.util.format.formatDuration

/** 单曲统计里的情绪、标签、速度与高潮位置；没有任何结论时不显示。 */
@Composable
internal fun SongMoodSummary(song: SongItem, modifier: Modifier = Modifier) {
    rememberTrackInsight(song)?.let { SongMoodSummary(it, modifier) }
}

@Composable
internal fun SongMoodSummary(insight: TrackInsight, modifier: Modifier = Modifier) {
    val mood = insight.mood
    // 粗略估计的位置还没有得到印证，不写成结论
    val chorus = insight.chorus?.takeUnless(TrackChorus::tentative)
    if (mood == null && chorus == null) return
    val locale = LocalConfiguration.current.locales[0]
    val percent = remember(locale) { NumberFormat.getPercentInstance(locale) }
    val facts = buildList {
        mood?.tags?.let(::addAll)
        mood?.bpm?.let { add(stringResource(CoreCommonR.string.track_insight_bpm, it)) }
        chorus?.let { add(stringResource(CoreCommonR.string.track_insight_chorus_at, formatDuration(it.main.startMs))) }
    }
    Column(modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(CoreCommonR.string.track_insight_mood_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            mood?.moods?.forEach { share -> MoodChip(share.mood, detail = percent.format(share.weight.toDouble())) }
            facts.forEach { InsightTagChip(it) }
        }
        Text(
            sourceLabel(chorus?.origins().orEmpty(), mood?.origins().orEmpty()),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun TrackChorus.origins(): List<InsightSource> = listOfNotNull(source, supplement)

private fun TrackMood.origins(): List<InsightSource> = listOfNotNull(source, supplement)

/** 两项各自合成，来源不同时分别写明。 */
@Composable
private fun sourceLabel(chorus: List<InsightSource>, mood: List<InsightSource>): String {
    val names = listOf(chorus, mood).filter { it.isNotEmpty() }.distinct().map { origins ->
        val titles = origins.map { stringResource(it.titleRes()) }
        if (titles.size > 1) stringResource(CoreCommonR.string.track_insight_source_both, titles[0], titles[1]) else titles.single()
    }
    return if (names.size > 1) stringResource(CoreCommonR.string.track_insight_source_mixed, names[0], names[1])
    else stringResource(CoreCommonR.string.track_insight_source_label, names.single())
}

internal fun InsightSource.titleRes(): Int = when (this) {
    InsightSource.Netease -> CoreCommonR.string.settings_track_insight_source_netease
    InsightSource.Local -> CoreCommonR.string.settings_track_insight_source_local
}
