package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.ImportPreviewState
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
    preview: ImportPreviewState?,
    onPreview: (ImportMatchCandidate) -> Unit,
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
            .padding(start = ImportPagePadding, end = 9.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ImportPreviewCover(
            url = row.coverUrl,
            preview = preview,
            onToggle = row.selected?.let { candidate -> { onPreview(candidate) } },
            dimmed = muted && preview == null,
            source = row.selected?.source,
            modifier = Modifier.settleWhenMatched(pending)
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (pending || row.selected != null) {
            ImportCheck(
                checked = row.included,
                onCheckedChange = onIncludedChange,
                label = stringResource(AppR.string.playlist_import_include),
                enabled = !pending
            )
        } else if (clickable) {
            HapticTextButton(onClick = onClick) { Text(stringResource(AppR.string.playlist_import_pick)) }
        }
    }
}

/** 等待匹配时封面缓慢明暗，有结果时弹回原大小 */
@Composable
private fun Modifier.settleWhenMatched(pending: Boolean): Modifier {
    val settled by animateFloatAsState(if (pending) 0f else 1f, NeriMotion.bouncy(), label = "playlist-import-settle")
    val breathing = if (pending) rememberPendingAlpha() else null
    return graphicsLayer {
        val scale = 0.88f + 0.12f * settled
        scaleX = scale
        scaleY = scale
        alpha = breathing?.value ?: 1f
    }
}

@Composable
private fun rememberPendingAlpha(): State<Float> = rememberInfiniteTransition(label = "playlist-import-pending")
    .animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "playlist-import-pending-alpha"
    )

@Composable
private fun ReviewRowSubtitle(row: PlaylistImportRow, status: PlaylistImportRowStatus) {
    val selected = row.selected
    // 标注用颜色区分：待确认的先提示核对，其余标出来源
    val tag = when {
        selected == null -> null
        status == PlaylistImportRowStatus.UNCERTAIN ->
            stringResource(AppR.string.playlist_import_status_uncertain) to ImportUncertainColor
        else -> selected.source.label() to selected.source.tint()
    }
    val detail = if (status == PlaylistImportRowStatus.UNMATCHED) {
        stringResource(AppR.string.playlist_import_status_unmatched)
    } else {
        row.displayArtist
    }
    AnimatedContent(
        targetState = tag to detail,
        transitionSpec = {
            (fadeIn(tween(220, delayMillis = 40)) + slideInVertically(NeriMotion.smooth()) { it / 2 })
                .togetherWith(fadeOut(tween(110)) + slideOutVertically(tween(160)) { -it / 2 })
        },
        label = "playlist-import-row-subtitle"
    ) { (shownTag, shownDetail) ->
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (shownTag != null) {
                Text(
                    text = shownTag.first,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = shownTag.second.copy(alpha = if (row.included) 1f else 0.6f),
                    maxLines = 1,
                    modifier = Modifier.alignByBaseline()
                )
            }
            Text(
                text = shownDetail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).alignByBaseline()
            )
        }
    }
}
