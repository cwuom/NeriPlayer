package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportPreview
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportSession
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportStage
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportSummary
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportUiState
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.matches
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.summarizeImportRows

/** 匹配中与匹配完共用这一页，匹配完才能导入 */
@Composable
internal fun PlaylistImportReviewContent(
    state: PlaylistImportUiState,
    session: PlaylistImportSession,
    preview: PlaylistImportPreview,
    onOpenCandidates: (rowIndex: Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val previewState by preview.state.collectAsStateWithLifecycle()
    val summary = remember(state.rows) { summarizeImportRows(state.rows) }
    val visibleRows = remember(state.rows, state.filter) { state.rows.filter { it.matches(state.filter) } }
    val headerModifier = Modifier.padding(horizontal = ImportPagePadding)
    val dockInset = LocalMiniPlayerHeight.current + ImportDockMargin
    Box(modifier = modifier.fillMaxSize().imePadding()) {
        LazyColumn(
            // 列表在操作栏背后淡完，操作栏和迷你播放器之间不会露出半截文字
            modifier = Modifier.fillMaxSize().importEdgeFade(bottom = 64.dp, clear = dockInset + ImportDockHeight / 2),
            contentPadding = PaddingValues(top = 8.dp, bottom = dockInset + ImportDockHeight + 40.dp)
        ) {
            item(key = "name", contentType = "header") {
                ImportNameEditor(state, session::setPlaylistName, headerModifier.padding(bottom = 24.dp))
            }
            item(key = "overview", contentType = "header") {
                ImportMatchOverview(state, summary, session::setFilter, headerModifier.padding(bottom = 14.dp))
            }
            item(key = "lyrics", contentType = "header") {
                ImportLyricsToggle(state.fetchLyrics, session::setFetchLyrics, headerModifier.padding(bottom = 14.dp))
            }
            item(key = "notices", contentType = "header") {
                ImportNotices(state, headerModifier.padding(bottom = 14.dp))
            }
            item(key = "tracks", contentType = "header") {
                ImportTracksHeader(
                    filter = state.filter,
                    summary = summary,
                    showBulkActions = visibleRows.any { it.selected != null },
                    onFilterChange = session::setFilter,
                    onSetAll = session::setAllIncluded,
                    modifier = Modifier.padding(top = 4.dp, bottom = 6.dp)
                )
            }
            if (visibleRows.isEmpty()) {
                item(key = "empty", contentType = "empty") { EmptyFilter(Modifier.animateItem()) }
            }
            items(visibleRows, key = { it.index }, contentType = { "row" }) { row ->
                PlaylistImportReviewRow(
                    row = row,
                    preview = previewState?.takeIf { it.key == row.selected?.key },
                    onPreview = preview::toggle,
                    onClick = { onOpenCandidates(row.index) },
                    onIncludedChange = { session.setIncluded(row.index, it) },
                    modifier = Modifier.animateItem()
                )
            }
        }
        ReviewDock(state, summary, session, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun EmptyFilter(modifier: Modifier) {
    Text(
        text = stringResource(AppR.string.playlist_import_filter_empty),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = modifier.fillMaxWidth().padding(vertical = 48.dp)
    )
}

@Composable
private fun ReviewDock(
    state: PlaylistImportUiState,
    summary: PlaylistImportSummary,
    session: PlaylistImportSession,
    modifier: Modifier
) {
    val matching = state.stage == PlaylistImportStage.MATCHING
    ImportDock(
        title = pluralStringResource(AppR.plurals.playlist_import_selected_count, summary.selected, summary.selected),
        subtitle = stringResource(
            AppR.string.playlist_import_source_summary,
            summary.selectedNetease,
            summary.selectedBilibili
        ),
        modifier = modifier
    ) {
        ImportButton(
            text = stringResource(if (matching) AppR.string.playlist_import_stop else AppR.string.playlist_import_action),
            onClick = if (matching) session::stopMatching else session::confirmImport,
            enabled = matching || summary.selected > 0,
            tone = if (matching) ImportButtonTone.NEUTRAL else ImportButtonTone.PRIMARY,
            forward = !matching
        )
    }
}
