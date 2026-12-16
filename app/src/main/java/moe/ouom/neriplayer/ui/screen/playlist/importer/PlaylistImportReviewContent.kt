package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportSession
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportStage
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportUiState
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.matches
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.summarizeImportRows

/** 匹配中与匹配完共用这一页，匹配完才能导入 */
@Composable
internal fun PlaylistImportReviewContent(
    state: PlaylistImportUiState,
    session: PlaylistImportSession,
    onOpenCandidates: (rowIndex: Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val summary = remember(state.rows) { summarizeImportRows(state.rows) }
    val visibleRows = remember(state.rows, state.filter) { state.rows.filter { it.matches(state.filter) } }
    val allIncluded = remember(visibleRows) {
        visibleRows.filter { it.selected != null }.takeIf { it.isNotEmpty() }?.all { it.included }
    }
    val matching = state.stage == PlaylistImportStage.MATCHING
    val headerModifier = Modifier.padding(horizontal = ImportPagePadding)
    Column(modifier = modifier.fillMaxSize().imePadding()) {
        LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(top = 8.dp, bottom = 12.dp)) {
            item(key = "options", contentType = "header") {
                ImportCard(
                    modifier = headerModifier.padding(bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    ImportNameEditor(state, session::setPlaylistName)
                    ImportSwitchRow(
                        title = stringResource(AppR.string.playlist_import_fetch_lyrics),
                        description = stringResource(AppR.string.playlist_import_fetch_lyrics_hint),
                        checked = state.fetchLyrics,
                        onCheckedChange = session::setFetchLyrics
                    )
                }
            }
            item(key = "notices", contentType = "header") {
                ImportNotices(state, headerModifier.padding(bottom = 16.dp))
            }
            item(key = "tracks", contentType = "header") {
                ImportTracksHeader(
                    filter = state.filter,
                    summary = summary,
                    allIncluded = allIncluded,
                    onFilterChange = session::setFilter,
                    onSetAll = session::setAllIncluded
                )
            }
            if (visibleRows.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    Text(
                        text = stringResource(AppR.string.playlist_import_filter_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp)
                    )
                }
            }
            items(visibleRows, key = { it.index }, contentType = { "row" }) { row ->
                PlaylistImportReviewRow(
                    row = row,
                    onClick = { onOpenCandidates(row.index) },
                    onIncludedChange = { session.setIncluded(row.index, it) },
                    modifier = Modifier.animateItem()
                )
            }
        }
        ImportBottomBar {
            if (matching) {
                ImportMatchProgress(state.progress, Modifier.padding(horizontal = ImportTextInset))
                ImportSecondaryButton(
                    text = stringResource(AppR.string.playlist_import_stop),
                    onClick = session::stopMatching
                )
            } else {
                ImportPrimaryButton(
                    text = if (summary.selected > 0) {
                        pluralStringResource(AppR.plurals.playlist_import_confirm, summary.selected, summary.selected)
                    } else {
                        stringResource(AppR.string.playlist_import_none_selected)
                    },
                    onClick = session::confirmImport,
                    enabled = summary.selected > 0
                )
            }
        }
    }
}
