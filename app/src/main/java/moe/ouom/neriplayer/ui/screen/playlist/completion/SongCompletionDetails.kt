package moe.ouom.neriplayer.ui.screen.playlist.completion

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.ui.component.common.swapText
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.stringResId
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationDetailLabel
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationLyricLines
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.R as AppR

@Composable
internal fun SongCompletionDetails(item: SongCompletionItem, coordinator: SongCompletionCoordinator) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (item.offered.isNotEmpty()) {
            SongCompletionPartTiles(item.offered, item.selected, onSelect = { part, selected -> coordinator.setSelected(item.key, part, selected) })
        }
        if (SongCompletionPart.COVER in item.offered) item.newCoverUrl?.let { CoverChange(item.song.shownCover(), it) }
        if (SongCompletionPart.LYRICS in item.wanted) LyricPreview(item)
        if (item.tracks.size > 1) TrackChoices(item) { coordinator.chooseTrack(item.key, it) }
        if (item.lyrics.size > 1 && SongCompletionPart.LYRICS in item.wanted) LyricChoices(item) { coordinator.chooseLyrics(item.key, it) }
    }
}

private data class ShownLyrics(val lyrics: String?, val note: String?, val isProblem: Boolean)

/** 换一首歌或换一份歌词时，旧的淡出、新的浮上来；还在找时先放几行占位 */
@Composable
private fun LyricPreview(item: SongCompletionItem) {
    val timed = item.timed
    val shown = when {
        item.refreshing && !item.timesOwnLyrics -> ShownLyrics(null, stringResource(AppR.string.song_completion_refreshing), isProblem = false)
        timed != null -> ShownLyrics(
            timed.lyrics, stringResource(AppR.string.song_completion_timed, timed.alignedLines, timed.totalLines), isProblem = false
        )
        else -> ShownLyrics(item.chosenLyrics?.lyrics ?: return, item.lyricNote()?.let { stringResource(it) }, isProblem = true)
    }
    AnimatedContent(targetState = shown, transitionSpec = { swapText() }, label = "lyric-preview") { content ->
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content.note?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (content.isProblem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
            }
            content.lyrics?.let { CurationLyricLines(it) } ?: LyricPlaceholder()
        }
    }
}

/** 歌词没有和歌声对上时，用户该知道的事 */
@StringRes
internal fun SongCompletionItem.lyricNote(): Int? = when {
    timing is SongLyricTiming.NoMatch -> AppR.string.song_completion_timing_no_match
    chosenLyrics?.timelineFits == false -> AppR.string.song_completion_timeline_shifted
    timing is SongLyricTiming.Unavailable -> AppR.string.song_completion_timing_unavailable
    else -> null
}

/** 几行长短不一的灰条，明暗慢慢起伏 */
@Composable
private fun LyricPlaceholder() {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val pulse = rememberInfiniteTransition(label = "lyric-placeholder").animateFloat(
        initialValue = 0.1f,
        targetValue = 0.22f,
        animationSpec = infiniteRepeatable(tween(760, easing = LinearEasing), RepeatMode.Reverse),
        label = "lyric-placeholder-pulse"
    )
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(96.dp)
            .padding(12.dp)
    ) {
        val bar = 10.dp.toPx()
        val step = size.height / PLACEHOLDER_WIDTHS.size
        PLACEHOLDER_WIDTHS.forEachIndexed { index, width ->
            drawRoundRect(color, Offset(0f, index * step), Size(size.width * width, bar), CornerRadius(bar / 2f), alpha = pulse.value)
        }
    }
}

private val PLACEHOLDER_WIDTHS = listOf(0.62f, 0.78f, 0.5f, 0.7f)

@Composable
private fun TrackChoices(item: SongCompletionItem, onChoose: (Int) -> Unit) {
    Choices(AppR.string.song_completion_found_songs, item.tracks, item.trackIndex, onChoose) { track ->
        CompletionCover(track.coverUrl, null, size = 36.dp, corner = 8.dp)
        ChoiceText(track.title, listOfNotNull(track.artist, track.confidence.warning()), Modifier.weight(1f))
    }
}

@Composable
private fun LyricChoices(item: SongCompletionItem, onChoose: (Int) -> Unit) {
    Choices(AppR.string.song_completion_found_lyrics, item.lyrics, item.lyricIndex, onChoose) { lyrics ->
        val wordTimed = if (lyrics.hasWordTiming) stringResource(CoreCommonR.string.lyrics_match_word_timed) else null
        ChoiceText(
            title = "${lyrics.title} - ${lyrics.artist}",
            notes = listOfNotNull(stringResource(lyrics.source.stringResId()), wordTimed, lyrics.confidence.warning()),
            modifier = Modifier.weight(1f)
        )
    }
}

/** 几个候选里选一个；顺序不变，只有底色滑到选中的那一行 */
@Composable
private fun <T> Choices(
    @StringRes title: Int,
    options: List<T>,
    selectedIndex: Int,
    onChoose: (Int) -> Unit,
    content: @Composable RowScope.(T) -> Unit
) {
    val context = LocalContext.current
    val shape = neriRoundedShape(14.dp)
    val track = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.45f)
    val highlight = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f)
    val position = animateFloatAsState(selectedIndex.toFloat(), NeriMotion.smooth(), label = "choice-position")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CurationDetailLabel(stringResource(title))
        Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .selectableGroup()
                .drawBehind {
                    // 每行都是单行标题加单行说明，高度一样
                    val row = size.height / options.size
                    drawRect(track)
                    drawRoundRect(highlight, Offset(0f, row * position.value), Size(size.width, row), CornerRadius(14.dp.toPx()))
                }
        ) {
            options.forEachIndexed { index, option ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .selectable(selected = index == selectedIndex, role = Role.RadioButton) {
                            if (index != selectedIndex) {
                                context.performHapticFeedback()
                                onChoose(index)
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    content(option)
                    DrawnCheck(checked = index == selectedIndex, size = 18.dp)
                }
            }
        }
    }
}

@Composable
private fun ChoiceText(title: String, notes: List<String>, modifier: Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            text = notes.joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun EditableLyricMatchConfidence.warning(): String? = when (this) {
    EditableLyricMatchConfidence.HIGH -> null
    EditableLyricMatchConfidence.MEDIUM -> stringResource(CoreCommonR.string.lyrics_match_confidence_medium)
    EditableLyricMatchConfidence.LOW -> stringResource(CoreCommonR.string.lyrics_match_confidence_low)
}
