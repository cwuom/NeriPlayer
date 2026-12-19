package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportDraft
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportFormat
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportOrder
import moe.ouom.neriplayer.ui.component.common.RollingText
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSegmentedTabs
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportUiState

private const val PREVIEW_ENTRY_COUNT = 5
private val orderChoices = listOf(
    PlaylistImportOrder.AUTO,
    PlaylistImportOrder.TITLE_FIRST,
    PlaylistImportOrder.ARTIST_FIRST
)

/** 粘贴后的识别结果：数量、前几首的拆分效果，以及识别不对时的两个调整项 */
@Composable
internal fun PlaylistImportDetected(
    state: PlaylistImportUiState,
    onOrderChange: (PlaylistImportOrder) -> Unit,
    onFirstLineIsSongChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val draft = state.draft
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (draft.isEmpty) {
            Text(
                text = stringResource(
                    if (state.parsing) AppR.string.playlist_import_parsing else AppR.string.playlist_import_detected_empty
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = ImportTextInset)
            )
        } else {
            DetectedSongs(draft)
        }
        FirstLineSwitch(state = state, onFirstLineIsSongChange = onFirstLineIsSongChange)
        if (draft.format == PlaylistImportFormat.PLAIN_TEXT && draft.entries.any { it.artist.isNotBlank() }) {
            OrderPicker(order = state.order, onOrderChange = onOrderChange)
        }
    }
}

@Composable
private fun DetectedSongs(draft: PlaylistImportDraft) {
    val songCount = draft.entries.size
    val linkText = draft.links.size.takeIf { it > 0 }?.let {
        pluralStringResource(AppR.plurals.playlist_import_link_count, it, it)
    }
    val title = if (songCount > 0) {
        pluralStringResource(AppR.plurals.playlist_import_song_count, songCount, songCount)
    } else {
        linkText.orEmpty()
    }
    val notes = listOfNotNull(
        // 首行当作歌单名时，名字写在下面的开关里，这里不再重复
        draft.name.takeIf { draft.leadingTitle == null },
        linkText.takeIf { songCount > 0 },
        draft.duplicateCount.takeIf { it > 0 }?.let {
            pluralStringResource(AppR.plurals.playlist_import_duplicate_count, it, it)
        },
        draft.truncatedCount.takeIf { it > 0 }?.let {
            pluralStringResource(AppR.plurals.playlist_import_truncated_count, it, it)
        },
        linkText?.let { stringResource(AppR.string.playlist_import_link_hint) }
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(modifier = Modifier.padding(horizontal = ImportTextInset), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            RollingText(text = title, style = MaterialTheme.typography.titleMedium)
            notes.forEach { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (songCount > 0) {
            ImportCard { DetectedPreview(draft.entries) }
        }
    }
}

@Composable
private fun DetectedPreview(entries: List<PlaylistImportEntry>) {
    val more = entries.size - PREVIEW_ENTRY_COUNT
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        entries.take(PREVIEW_ENTRY_COUNT).forEachIndexed { index, entry ->
            DetectedEntryLine(entry, Modifier.importStagger(index))
        }
        if (more > 0) {
            Text(
                text = pluralStringResource(AppR.plurals.playlist_import_more_count, more, more),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** 歌名靠左、歌手靠右，拆错时一眼能看出来 */
@Composable
private fun DetectedEntryLine(entry: PlaylistImportEntry, modifier: Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = entry.title.ifBlank { entry.raw },
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (entry.artist.isNotBlank()) {
            Text(
                text = entry.artist,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(max = 160.dp)
            )
        }
    }
}

/** 首行被当成歌单名时给出开关：判断错了就会少导入一首歌，需要让用户能改 */
@Composable
private fun FirstLineSwitch(state: PlaylistImportUiState, onFirstLineIsSongChange: (Boolean) -> Unit) {
    val leadingTitle = state.draft.leadingTitle
    if (leadingTitle == null && !state.firstLineIsSong) return
    val firstLine = leadingTitle ?: remember(state.text) {
        state.text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
    }
    ImportCard {
        ImportSwitchRow(
            title = stringResource(AppR.string.playlist_import_first_line_as_name),
            description = firstLine,
            checked = leadingTitle != null,
            onCheckedChange = { onFirstLineIsSongChange(!it) }
        )
    }
}

@Composable
private fun OrderPicker(order: PlaylistImportOrder, onOrderChange: (PlaylistImportOrder) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(AppR.string.playlist_import_order_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = ImportTextInset)
        )
        MiuixSettingsSegmentedTabs(
            labels = listOf(
                stringResource(AppR.string.playlist_import_order_auto),
                stringResource(AppR.string.playlist_import_order_title_first),
                stringResource(AppR.string.playlist_import_order_artist_first)
            ),
            selectedIndex = orderChoices.indexOf(order).coerceAtLeast(0),
            onSelectedIndexChange = { onOrderChange(orderChoices[it]) }
        )
    }
}
