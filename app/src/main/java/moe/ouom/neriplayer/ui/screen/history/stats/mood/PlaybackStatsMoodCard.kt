package moe.ouom.neriplayer.ui.screen.history.stats.mood

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayCoverUrl
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.model.stats.TrackStat
import moe.ouom.neriplayer.data.stats.PlaybackStatsQuery
import moe.ouom.neriplayer.data.stats.insight.MoodListeningInsights
import moe.ouom.neriplayer.data.stats.insight.MoodTrackListening
import moe.ouom.neriplayer.data.stats.toPlaybackStatsSongItem
import moe.ouom.neriplayer.ui.component.insight.InsightTagChip
import moe.ouom.neriplayer.ui.component.insight.MoodChip
import moe.ouom.neriplayer.ui.component.insight.MoodGlyph
import moe.ouom.neriplayer.ui.component.insight.labelRes
import moe.ouom.neriplayer.ui.screen.history.stats.StatsArtwork
import moe.ouom.neriplayer.ui.screen.history.stats.StatsHeading
import moe.ouom.neriplayer.ui.screen.history.stats.StatsInsightCard
import moe.ouom.neriplayer.ui.screen.history.stats.statsDuration
import moe.ouom.neriplayer.ui.screen.history.stats.statsNumber
import moe.ouom.neriplayer.ui.screen.history.stats.statsPercent
import moe.ouom.neriplayer.ui.theme.NeriDesign

private const val MAX_MOODS = 6
private const val MAX_TAGS = 8
private const val MAX_TRACKS = 5

@Composable
internal fun PlaybackStatsMoodInsights(
    query: PlaybackStatsQuery,
    offlineMode: Boolean,
    onTrackClick: (TrackStat) -> Unit
) {
    val insights by rememberMoodListening(query)
    insights?.let { PlaybackStatsMoodCard(it, offlineMode, onTrackClick) }
}

/** 一段时间里听了哪些情绪。点一种情绪会列出听得最多的那几首。 */
@Composable
internal fun PlaybackStatsMoodCard(
    insights: MoodListeningInsights,
    offlineMode: Boolean,
    onTrackClick: (TrackStat) -> Unit,
    modifier: Modifier = Modifier
) {
    if (insights.moods.isEmpty() && insights.tags.isEmpty()) return
    var selectedName by rememberSaveable { mutableStateOf<String?>(null) }
    val shown = insights.moods.take(MAX_MOODS)
    val selected = shown.firstOrNull { it.mood.name == selectedName }
    val toggle = { mood: MusicMood -> selectedName = mood.name.takeIf { it != selectedName } }
    StatsInsightCard(modifier.testTag("statsMoodInsights")) {
        StatsHeading(stringResource(CoreCommonR.string.track_insight_mood_title))
        Text(
            stringResource(
                CoreCommonR.string.track_insight_mood_coverage,
                statsNumber(insights.analyzedTracks.toLong()), statsNumber(insights.totalTracks.toLong())
            ),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (shown.isNotEmpty()) {
            val summary = shown.map { entry ->
                stringResource(
                    CoreCommonR.string.track_insight_mood_share,
                    stringResource(entry.mood.labelRes()), statsPercent(entry.share.toDouble())
                )
            }.joinToString()
            MoodSpectrum(
                insights.moods, MAX_MOODS, selected?.mood,
                stringResource(CoreCommonR.string.track_insight_mood_spectrum, summary), toggle,
                Modifier.padding(vertical = 4.dp)
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                shown.forEach { entry ->
                    MoodChip(
                        entry.mood, detail = statsPercent(entry.share.toDouble()),
                        selected = entry == selected, onClick = { toggle(entry.mood) }
                    )
                }
            }
            AnimatedVisibility(selected != null) {
                // 换一种情绪就从头读取，读完之前不能还挂着上一种情绪的歌；只是收听时长变化时不必清空
                key(selected?.mood) {
                    MoodTracks(selected?.tracks.orEmpty().take(MAX_TRACKS), offlineMode, onTrackClick)
                }
            }
        }
        if (insights.tags.isNotEmpty()) {
            Text(
                stringResource(CoreCommonR.string.track_insight_mood_tags),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 8.dp)
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                insights.tags.take(MAX_TAGS).forEach { InsightTagChip(it.tag, detail = statsNumber(it.trackCount.toLong())) }
            }
        }
    }
}

@Composable
private fun MoodTracks(listened: List<MoodTrackListening>, offlineMode: Boolean, onTrackClick: (TrackStat) -> Unit) {
    val tracks by rememberMoodTracks(listened)
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        tracks.forEach { track ->
            val song = track.toPlaybackStatsSongItem()
            Row(
                Modifier.fillMaxWidth().clip(NeriDesign.tokens.coverSmallShape)
                    .clickable(role = Role.Button) { onTrackClick(track) }
                    .heightIn(min = 52.dp).padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                StatsArtwork(song.displayCoverUrl(), offlineMode, 36.dp)
                Column(Modifier.weight(1f)) {
                    Text(song.displayName(), style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(song.displayArtist(), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(statsDuration(track.totalListenMs), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** 排行列表里一首歌的情绪与曲风，放在歌手名下面；没有记录时不占位置。 */
@Composable
internal fun StatTrackMoodLine(identityKey: String) {
    val mood = LocalTrackMoods.current[identityKey]?.takeIf { it.moods.isNotEmpty() || it.tags.isNotEmpty() } ?: return
    TrackMoodLine(mood, Modifier.padding(top = 4.dp).testTag("statsTrackMood_$identityKey"))
}

@Composable
private fun TrackMoodLine(mood: TrackMood, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        mood.moods.take(3).forEach { share ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                MoodGlyph(share.mood)
                MoodLineText(stringResource(share.mood.labelRes()))
            }
        }
        val tag = mood.tags.firstOrNull()
        if (tag != null) MoodLineText(tag)
    }
}

@Composable
private fun MoodLineText(text: String) {
    Text(
        text, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}
