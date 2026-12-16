package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.component.common.NeriChoiceChip
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportFilter
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportProgress
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportSummary
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportUiState

/** 歌单名直接在卡片里改，不再套一个输入框 */
@Composable
internal fun ImportNameEditor(
    state: PlaylistImportUiState,
    onNameChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val label = stringResource(AppR.string.playlist_import_name_label)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(text = label, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        BasicTextField(
            value = state.playlistName,
            onValueChange = onNameChange,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            singleLine = true,
            textStyle = MaterialTheme.typography.titleMedium.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            decorationBox = { innerTextField ->
                Box {
                    if (state.playlistName.isEmpty()) {
                        Text(
                            text = stringResource(AppR.string.playlist_import_default_name),
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.onSurfaceVariant.copy(alpha = 0.6f)
                        )
                    }
                    innerTextField()
                }
            }
        )
        if (state.appendsToExisting) {
            Text(
                text = stringResource(AppR.string.playlist_import_name_append),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun ImportMatchProgress(progress: PlaylistImportProgress, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(AppR.string.playlist_import_matching),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = stringResource(AppR.string.playlist_import_count_progress, progress.done, progress.total),
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        ImportProgressBar(fraction = progress.fraction, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
internal fun ImportNotices(state: PlaylistImportUiState, modifier: Modifier = Modifier) {
    val notices = listOf(
        AppR.plurals.playlist_import_notice_links_failed to state.failedLinkCount,
        AppR.plurals.playlist_import_notice_remote_missing to state.missingRemoteCount,
        AppR.plurals.playlist_import_truncated_count to state.truncatedLinkCount,
        AppR.plurals.playlist_import_notice_netease_unavailable to state.neteaseUnavailableCount
    ).filter { it.second > 0 }
    if (notices.isEmpty()) return
    Column(modifier = modifier.padding(horizontal = ImportTextInset), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        notices.forEach { (text, count) ->
            Text(
                text = pluralStringResource(text, count, count),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

/** 筛选条，以及来源统计和全选 */
@Composable
internal fun ImportTracksHeader(
    filter: PlaylistImportFilter,
    summary: PlaylistImportSummary,
    /** 当前筛选下没有可勾选的歌曲时为 null，不显示全选 */
    allIncluded: Boolean?,
    onFilterChange: (PlaylistImportFilter) -> Unit,
    onSetAll: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val chips = listOf(
        Triple(PlaylistImportFilter.ALL, AppR.string.playlist_import_filter_all, summary.total),
        Triple(PlaylistImportFilter.MATCHED, AppR.string.playlist_import_filter_matched, summary.matched),
        Triple(PlaylistImportFilter.UNCERTAIN, AppR.string.playlist_import_filter_uncertain, summary.uncertain),
        Triple(PlaylistImportFilter.UNMATCHED, AppR.string.playlist_import_filter_unmatched, summary.unmatched)
    ).filter { (value, _, count) -> count > 0 || value == PlaylistImportFilter.ALL || value == filter }
    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = ImportPagePadding),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            chips.forEach { (value, label, count) ->
                NeriChoiceChip(
                    selected = filter == value,
                    onClick = { onFilterChange(value) },
                    label = stringResource(label, count)
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(start = ImportPagePadding, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                // 还没有结果时留空，行高不变，列表不会跳
                text = if (summary.neteaseFound + summary.bilibiliFound > 0) {
                    stringResource(
                        AppR.string.playlist_import_source_summary,
                        summary.neteaseFound,
                        summary.bilibiliFound
                    )
                } else {
                    ""
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            if (allIncluded != null) {
                HapticTextButton(onClick = { onSetAll(!allIncluded) }) {
                    Text(
                        stringResource(
                            if (allIncluded) AppR.string.playlist_import_select_none else AppR.string.playlist_import_select_all
                        )
                    )
                }
            }
        }
    }
}
