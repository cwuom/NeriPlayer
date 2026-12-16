package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource
import moe.ouom.neriplayer.ui.theme.NeriDesign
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
            .padding(start = NeriDesign.tokens.pageHorizontalPadding, end = 8.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ImportCover(
            url = row.coverUrl,
            dimmed = muted,
            source = row.selected?.source,
            modifier = if (pending) Modifier.alpha(rememberPendingAlpha()) else Modifier
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = row.displayTitle,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (muted) 0.55f else 1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            ReviewRowSubtitle(row, status)
            if (row.showsSourceText()) {
                Text(
                    text = stringResource(AppR.string.playlist_import_original_text, row.sourceText),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        ReviewRowTrailing(row, status, clickable, onClick, onIncludedChange)
    }
}

/** 还在匹配的行让封面缓慢呼吸，提示它没有卡住 */
@Composable
private fun rememberPendingAlpha(): Float {
    val transition = rememberInfiniteTransition(label = "playlist-import-pending")
    val alpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "playlist-import-pending-alpha"
    )
    return alpha
}

@Composable
private fun ReviewRowSubtitle(row: PlaylistImportRow, status: PlaylistImportRowStatus) {
    val colors = MaterialTheme.colorScheme
    val selected = row.selected
    when {
        status == PlaylistImportRowStatus.PENDING -> Text(
            text = stringResource(AppR.string.playlist_import_status_pending),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant
        )
        selected == null -> Text(
            text = stringResource(AppR.string.playlist_import_status_unmatched),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        else -> Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (status == PlaylistImportRowStatus.UNCERTAIN) {
                Text(
                    text = stringResource(AppR.string.playlist_import_status_uncertain, selected.score),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = ImportUncertainColor,
                    maxLines = 1
                )
            } else {
                Text(
                    text = selected.source.label(),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = selected.source.tint().copy(alpha = if (row.included) 1f else 0.6f),
                    maxLines = 1
                )
            }
            Text(
                text = row.displayArtist,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
        }
    }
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
            modifier = Modifier.padding(horizontal = 15.dp).size(18.dp),
            strokeWidth = 2.dp
        )
        row.selected != null -> ImportCheck(
            checked = row.included,
            onCheckedChange = onIncludedChange,
            label = stringResource(AppR.string.playlist_import_include)
        )
        clickable -> ImportSoftButton(
            text = stringResource(AppR.string.playlist_import_pick),
            onClick = onClick,
            modifier = Modifier.padding(end = 8.dp),
            height = 34.dp
        )
    }
}
