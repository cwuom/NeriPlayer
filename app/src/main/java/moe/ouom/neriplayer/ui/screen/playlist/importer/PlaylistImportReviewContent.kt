package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportFilter
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportSession
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportStage
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportSummary
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportUiState
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.matches
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.summarizeImportRows

/** 匹配中与匹配完共用这一页：结果一首首冒出来，匹配完才能点导入 */
@Composable
internal fun PlaylistImportReviewContent(
    state: PlaylistImportUiState,
    session: PlaylistImportSession,
    onOpenCandidates: (rowIndex: Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val summary = remember(state.rows) { summarizeImportRows(state.rows) }
    val visibleRows = remember(state.rows, state.filter) { state.rows.filter { it.matches(state.filter) } }
    val headerModifier = Modifier.padding(horizontal = NeriDesign.tokens.pageHorizontalPadding)
    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 128.dp + LocalMiniPlayerHeight.current)
        ) {
            item(key = "name", contentType = "header") {
                ImportNameEditor(state, session::setPlaylistName, headerModifier.padding(bottom = 24.dp))
            }
            item(key = "overview", contentType = "header") {
                ImportMatchOverview(state, summary, headerModifier.padding(bottom = 14.dp))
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
                    showBulkActions = state.filter != PlaylistImportFilter.UNMATCHED &&
                        visibleRows.any { it.selected != null },
                    onFilterChange = session::setFilter,
                    onSetAll = session::setAllIncluded,
                    modifier = Modifier.padding(top = 8.dp, bottom = 6.dp)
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
        ReviewDock(
            state = state,
            summary = summary,
            onStop = session::stopMatching,
            onConfirm = session::confirmImport,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}

@Composable
private fun ReviewDock(
    state: PlaylistImportUiState,
    summary: PlaylistImportSummary,
    onStop: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier
) {
    val matching = state.stage == PlaylistImportStage.MATCHING
    val sources = stringResource(
        AppR.string.playlist_import_selected_summary,
        summary.selectedNetease,
        summary.selectedBilibili
    )
    val title = when {
        matching -> stringResource(
            AppR.string.playlist_import_dock_matching,
            state.progress.done,
            state.progress.total
        )
        summary.selected > 0 ->
            pluralStringResource(AppR.plurals.playlist_import_dock_selected, summary.selected, summary.selected)
        else -> stringResource(AppR.string.playlist_import_dock_none)
    }
    ImportDock(
        title = title,
        modifier = modifier,
        subtitle = sources.takeIf { summary.selected > 0 },
        emphasized = matching || summary.selected > 0
    ) {
        if (matching) {
            ImportSoftButton(
                text = stringResource(AppR.string.playlist_import_dock_stop),
                onClick = onStop,
                tint = MaterialTheme.colorScheme.onSurface,
                height = 52.dp
            )
        } else {
            ImportPrimaryButton(
                text = stringResource(AppR.string.playlist_import_dock_import),
                onClick = onConfirm,
                enabled = summary.selected > 0
            )
        }
    }
}
