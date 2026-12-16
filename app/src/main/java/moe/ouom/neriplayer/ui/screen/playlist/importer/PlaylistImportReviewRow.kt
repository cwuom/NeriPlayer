package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportRow
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportRowStatus

/** 匹配出来的歌名和用户写的对不上时，把原文摆在下面方便核对 */
internal fun PlaylistImportRow.showsSourceText(): Boolean {
    if (selected == null || selected.direct) return false
    if (status == PlaylistImportRowStatus.UNCERTAIN) return true
    return entry.title.isNotBlank() && !displayTitle.contains(entry.title.trim(), ignoreCase = true)
}

@Composable
internal fun ImportMatchSource.label(): String = stringResource(
    when (this) {
        ImportMatchSource.NETEASE -> AppR.string.playlist_import_source_netease
        ImportMatchSource.BILIBILI -> AppR.string.playlist_import_source_bilibili
    }
)

@Composable
internal fun PlaylistImportReviewRow(
    row: PlaylistImportRow,
    onClick: () -> Unit,
    onIncludedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val status = row.status
    val pending = status == PlaylistImportRowStatus.PENDING
    val clickable = !pending && row.candidates.isNotEmpty()
    val muted = !pending && !row.willImport
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = clickable, onClick = onClick)
            .padding(start = ImportPagePadding, end = 8.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ImportCover(url = row.coverUrl, dimmed = muted)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = row.displayTitle,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (muted) 0.55f else 1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            ReviewRowSubtitle(row, status)
            if (row.showsSourceText()) {
                Text(
                    text = stringResource(AppR.string.playlist_import_original_text, row.sourceText),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        ReviewRowTrailing(row, status, clickable, onClick, onIncludedChange)
    }
}

@Composable
private fun ReviewRowSubtitle(row: PlaylistImportRow, status: PlaylistImportRowStatus) {
    val selected = row.selected
    val uncertain = stringResource(AppR.string.playlist_import_status_uncertain)
    val text = when {
        status == PlaylistImportRowStatus.PENDING -> row.displayArtist
        selected == null -> stringResource(AppR.string.playlist_import_status_unmatched)
        else -> listOf(row.displayArtist, selected.source.label()).filter { it.isNotBlank() }.joinToString(" · ")
    }
    if (text.isBlank()) return
    Text(
        text = buildAnnotatedString {
            if (status == PlaylistImportRowStatus.UNCERTAIN) {
                withStyle(SpanStyle(color = ImportUncertainColor)) { append(uncertain) }
                append(" · ")
            }
            append(text)
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun ReviewRowTrailing(
    row: PlaylistImportRow,
    status: PlaylistImportRowStatus,
    clickable: Boolean,
    onClick: () -> Unit,
    onIncludedChange: (Boolean) -> Unit
) {
    when {
        status == PlaylistImportRowStatus.PENDING -> CircularProgressIndicator(
            modifier = Modifier.padding(horizontal = 16.dp).size(16.dp),
            strokeWidth = 2.dp
        )
        row.selected != null -> ImportCheck(
            checked = row.included,
            onCheckedChange = onIncludedChange,
            label = stringResource(AppR.string.playlist_import_include)
        )
        clickable -> HapticTextButton(onClick = onClick) {
            Text(stringResource(AppR.string.playlist_import_pick))
        }
    }
}
