package moe.ouom.neriplayer.ui.screen.playlist.completion

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.platform.completion.CompletedLyrics
import moe.ouom.neriplayer.platform.completion.CompletedTrack
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.stringResId
import moe.ouom.neriplayer.ui.screen.playlist.curation.ConfidenceChip
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationAlternativeRow
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationChip
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationCoverThumb
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationDetailLabel
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationFilterChip
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationLyricLines
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationReviewRowFrame
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationRowNote
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationSongLines
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationSwitchRow
import moe.ouom.neriplayer.ui.screen.playlist.curation.localCurationMaxHeight
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsInlineMessage
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsOutlinedButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR

@Composable
internal fun SongCompletionReviewContent(session: SongCompletionSession, coordinator: SongCompletionCoordinator) {
    var filter by rememberSaveable { mutableStateOf(SongCompletionFilter.ALL) }
    var expandedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val shown = remember(session.items, filter) { session.items.filter { it.matches(filter) } }
    val listMaxHeight = localCurationMaxHeight(0.48f)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (session.cancelled) {
            MiuixSettingsInlineMessage(message = stringResource(AppR.string.song_completion_stopped), isSuccess = true)
        }
        SongCompletionFilters(session, filter) { filter = it }
        SelectionBar(session, coordinator::setAllSelected)
        if (shown.isEmpty()) {
            EmptyFilter()
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = listMaxHeight)
                    .weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(shown, key = SongCompletionItem::key) { item ->
                    SongCompletionRow(
                        item = item,
                        expanded = expandedKey == item.key,
                        onToggleExpanded = { expandedKey = item.key.takeIf { it != expandedKey } },
                        coordinator = coordinator,
                        modifier = Modifier.animateItem()
                    )
                }
            }
        }
        Text(
            text = stringResource(AppR.string.song_completion_save_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        ReviewButtons(session.selectedCount, onDiscard = coordinator::dismiss, onSave = { coordinator.save() })
    }
}

@Composable
private fun SongCompletionFilters(session: SongCompletionSession, selected: SongCompletionFilter, onSelect: (SongCompletionFilter) -> Unit) {
    val counts = remember(session.items) { SongCompletionFilter.entries.associateWith { option -> session.items.count { it.matches(option) } } }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SongCompletionFilter.entries.forEach { option ->
            CurationFilterChip("${stringResource(option.label)} ${counts[option]}", selected == option) { onSelect(option) }
        }
    }
}

@Composable
private fun SelectionBar(session: SongCompletionSession, onSelectAll: (Boolean) -> Unit) {
    val allSelected = remember(session.items) {
        session.items.none { it.phase == SongCompletionPhase.READY && it.selected != it.offered }
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = pluralStringResource(AppR.plurals.local_curation_selected_count, session.selectedCount, session.selectedCount),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        MiuixSettingsTextButton(onClick = { onSelectAll(!allSelected) }, enabled = session.count(SongCompletionPhase.READY) > 0) {
            Text(stringResource(if (allSelected) CoreCommonR.string.action_deselect_all else CoreCommonR.string.action_select_all))
        }
    }
}

@Composable
private fun EmptyFilter() {
    Text(
        text = stringResource(AppR.string.local_curation_review_empty),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp),
        textAlign = TextAlign.Center
    )
}

@Composable
private fun ReviewButtons(selectedCount: Int, onDiscard: () -> Unit, onSave: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        MiuixSettingsOutlinedButton(onClick = onDiscard, modifier = Modifier.weight(1f)) {
            Text(stringResource(CoreCommonR.string.action_cancel))
        }
        MiuixSettingsButton(onClick = onSave, enabled = selectedCount > 0, modifier = Modifier.weight(1.4f)) {
            Text(pluralStringResource(AppR.plurals.song_completion_save_count, selectedCount, selectedCount))
        }
    }
}

@Composable
private fun SongCompletionRow(
    item: SongCompletionItem,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    coordinator: SongCompletionCoordinator,
    modifier: Modifier = Modifier
) {
    val ready = item.phase == SongCompletionPhase.READY
    CurationReviewRowFrame(
        highlighted = item.hasSelection,
        expandable = ready,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        selection = item.selectionState(),
        selectable = ready && item.offered.isNotEmpty(),
        onSelect = { coordinator.setSelected(item.key, it) },
        modifier = modifier,
        cover = {
            val cover = item.newCoverUrl.takeIf { SongCompletionPart.COVER in item.wanted }
            CurationCoverThumb(model = cover ?: item.song.customCoverUrl ?: item.song.coverUrl, isNew = cover != null)
        },
        summary = { SongCompletionSummary(item) },
        details = { SongCompletionDetails(item, coordinator) }
    )
}

internal fun SongCompletionItem.selectionState(): ToggleableState = when {
    selected.isEmpty() -> ToggleableState.Off
    selected.containsAll(offered) -> ToggleableState.On
    else -> ToggleableState.Indeterminate
}

@Composable
private fun ColumnScope.SongCompletionSummary(item: SongCompletionItem) {
    val names = item.newNames
    if (item.phase != SongCompletionPhase.READY) {
        CurationSongLines(item.song.displayName(), item.song.displayArtist())
        CurationRowNote(songCompletionStatus(item))
        return
    }
    CurationSongLines(names?.title ?: item.song.displayName(), names?.artist ?: item.song.displayArtist())
    if (names != null) CurationRowNote(stringResource(AppR.string.song_completion_original_title, item.song.displayName()))
    SongCompletionChips(item)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SongCompletionChips(item: SongCompletionItem) {
    val colors = MaterialTheme.colorScheme
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item.offered.forEach { part ->
            CurationChip(stringResource(part.label), colors.surfaceContainerHighest, colors.onSurface)
        }
        ConfidenceChip(item.shownConfidence())
        if (SongCompletionPart.LYRICS in item.offered && (item.timed != null || item.chosenLyrics?.hasWordTiming == true)) {
            CurationChip(stringResource(CoreCommonR.string.lyrics_match_word_timed), colors.tertiaryContainer, colors.onTertiaryContainer)
        }
    }
}

/** 几部分里最没把握的那一个；歌词和歌声对上过就不用再看它 */
internal fun SongCompletionItem.shownConfidence(): EditableLyricMatchConfidence = minOf(
    track?.confidence ?: EditableLyricMatchConfidence.HIGH,
    chosenLyrics?.confidence?.takeIf { SongCompletionPart.LYRICS in offered && timed == null } ?: EditableLyricMatchConfidence.HIGH
)

@Composable
private fun SongCompletionDetails(item: SongCompletionItem, coordinator: SongCompletionCoordinator) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (item.refreshing) RefreshingLyrics()
        if (SongCompletionPart.LYRICS in item.wanted) item.chosenLyrics?.let { LyricDetails(item, it) }
        Column {
            item.offered.forEach { part ->
                CurationSwitchRow(
                    title = stringResource(part.label),
                    description = null,
                    checked = part in item.selected,
                    onCheckedChange = { coordinator.setSelected(item.key, part, it) }
                )
            }
        }
        OtherTracks(item) { coordinator.chooseTrack(item.key, it) }
        OtherLyrics(item) { coordinator.chooseLyrics(item.key, it) }
    }
}

@Composable
private fun RefreshingLyrics() {
    CurationDetailLabel(stringResource(AppR.string.song_completion_refreshing))
    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
}

@Composable
private fun LyricDetails(item: SongCompletionItem, lyrics: CompletedLyrics) {
    val timed = item.timed
    val note = item.lyricNote()
    if (timed != null) {
        LyricNote(stringResource(AppR.string.song_completion_timed, timed.alignedLines, timed.totalLines), isProblem = false)
    } else if (note != null) {
        LyricNote(stringResource(note), isProblem = true)
    }
    CurationLyricLines(timed?.lyrics ?: lyrics.lyrics)
}

/** 歌词没有和歌声对上时，用户该知道的事 */
@StringRes
internal fun SongCompletionItem.lyricNote(): Int? = when {
    timing is SongLyricTiming.NoMatch -> AppR.string.song_completion_timing_no_match
    chosenLyrics?.timelineFits == false -> AppR.string.song_completion_timeline_shifted
    timing is SongLyricTiming.Unavailable -> AppR.string.song_completion_timing_unavailable
    else -> null
}

@Composable
private fun LyricNote(text: String, isProblem: Boolean) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = if (isProblem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    )
}

@Composable
private fun OtherTracks(item: SongCompletionItem, onChoose: (Int) -> Unit) {
    if (item.tracks.size < 2) return
    CurationDetailLabel(stringResource(AppR.string.song_completion_other_songs))
    item.tracks.forEachIndexed { index, track -> if (index != item.trackIndex) TrackRow(track) { onChoose(index) } }
}

@Composable
private fun TrackRow(track: CompletedTrack, onClick: () -> Unit) {
    CurationAlternativeRow(title = track.title, subtitle = track.artist, confidence = track.confidence, onClick = onClick)
}

@Composable
private fun OtherLyrics(item: SongCompletionItem, onChoose: (Int) -> Unit) {
    if (item.lyrics.size < 2 || SongCompletionPart.LYRICS !in item.wanted) return
    CurationDetailLabel(stringResource(AppR.string.song_completion_other_lyrics))
    item.lyrics.forEachIndexed { index, lyrics ->
        if (index != item.lyricIndex) CurationAlternativeRow(
            title = "${lyrics.title} - ${lyrics.artist}",
            subtitle = stringResource(lyrics.source.stringResId()),
            confidence = lyrics.confidence,
            onClick = { onChoose(index) }
        )
    }
}

private val SongCompletionFilter.label: Int
    @StringRes get() = when (this) {
        SongCompletionFilter.ALL -> AppR.string.local_curation_filter_all
        SongCompletionFilter.READY -> AppR.string.song_completion_filter_ready
        SongCompletionFilter.ATTENTION -> AppR.string.local_curation_filter_attention
        SongCompletionFilter.REST -> AppR.string.song_completion_filter_rest
    }
