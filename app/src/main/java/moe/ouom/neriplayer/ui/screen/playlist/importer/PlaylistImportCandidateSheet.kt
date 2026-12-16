package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchCandidate
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.ImportPreviewState
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportRow
import moe.ouom.neriplayer.util.format.formatDuration

/** 自动匹配的不对时，从两个平台的搜索结果里手动换一个 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistImportCandidateSheet(
    row: PlaylistImportRow,
    preview: ImportPreviewState?,
    onPreview: (ImportMatchCandidate) -> Unit,
    onSelect: (candidateKey: String?) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    DensityScaledModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .bottomSheetScrollGuard()
                .padding(bottom = 8.dp)
                .windowInsetsPadding(WindowInsets.navigationBars)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(AppR.string.playlist_import_candidates_title),
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    text = stringResource(AppR.string.playlist_import_original_text, row.sourceText),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (row.candidates.isEmpty()) {
                Text(
                    text = stringResource(AppR.string.playlist_import_candidates_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 24.dp)
                )
            }
            // 不占满：窗口矮的时候先把「不导入此歌曲」的位置留出来，列表在剩下的高度里滚动
            LazyColumn(modifier = Modifier.weight(1f, fill = false).heightIn(max = 460.dp)) {
                items(row.candidates, key = { it.key }) { candidate ->
                    CandidateRow(
                        candidate = candidate,
                        chosen = row.included && row.selected?.key == candidate.key,
                        preview = preview?.takeIf { it.key == candidate.key },
                        onPreview = { onPreview(candidate) },
                        onClick = { onSelect(candidate.key) }
                    )
                }
            }
            if (row.willImport) {
                HapticTextButton(
                    onClick = { onSelect(null) },
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp).fillMaxWidth()
                ) {
                    Text(text = stringResource(AppR.string.playlist_import_candidates_skip), color = colors.error)
                }
            }
        }
    }
}

@Composable
private fun CandidateRow(
    candidate: ImportMatchCandidate,
    chosen: Boolean,
    preview: ImportPreviewState?,
    onPreview: () -> Unit,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val song = candidate.song
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 选中状态不能只靠对勾图标，读屏也要能读到
            .selectable(selected = chosen, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ImportPreviewCover(url = song.coverUrl, preview = preview, onToggle = onPreview)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = song.name,
                style = MaterialTheme.typography.bodyLarge,
                color = if (chosen) colors.primary else colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = listOfNotNull(
                    song.artist.takeIf { it.isNotBlank() },
                    song.durationMs.takeIf { it > 0L }?.let(::formatDuration),
                    candidate.source.label()
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (chosen) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}
