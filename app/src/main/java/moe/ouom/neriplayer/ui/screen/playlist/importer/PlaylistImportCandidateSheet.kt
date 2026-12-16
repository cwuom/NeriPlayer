package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchConfidence
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportRow
import moe.ouom.neriplayer.util.format.formatDuration

/** 自动挑的不对时，从两个平台的搜索结果里手动换一个 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistImportCandidateSheet(
    row: PlaylistImportRow,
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
                .padding(bottom = 16.dp)
                .windowInsetsPadding(WindowInsets.navigationBars),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(AppR.string.playlist_import_candidates_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                // 用户原本写的那一行，像引用一样立在左边一条色线旁
                Row(
                    modifier = Modifier.height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .background(importAccentBrush())
                    )
                    Text(
                        text = row.sourceText,
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (row.candidates.isEmpty()) {
                Text(
                    text = stringResource(AppR.string.playlist_import_candidates_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 24.dp)
                )
            }
            LazyColumn(
                // 不占满：窗口矮的时候先把下面「不导入这首」的位置留出来，列表自己在剩下的高度里滚
                modifier = Modifier.weight(1f, fill = false).heightIn(max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(row.candidates, key = { it.key }) { candidate ->
                    CandidateRow(
                        candidate = candidate,
                        chosen = row.included && row.selected?.key == candidate.key,
                        onClick = { onSelect(candidate.key) }
                    )
                }
            }
            if (row.willImport) {
                ImportSoftButton(
                    text = stringResource(AppR.string.playlist_import_candidates_skip),
                    onClick = { onSelect(null) },
                    modifier = Modifier.padding(horizontal = 24.dp).fillMaxWidth(),
                    tint = colors.error,
                    height = 48.dp
                )
            }
        }
    }
}

@Composable
private fun CandidateRow(
    candidate: ImportMatchCandidate,
    chosen: Boolean,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val song = candidate.song
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(if (chosen) colors.primary.copy(alpha = 0.10f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ImportCover(url = song.coverUrl, source = candidate.source)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = song.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = candidate.source.label(),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = candidate.source.tint(),
                    maxLines = 1
                )
                Text(
                    text = listOfNotNull(
                        song.artist.takeIf { it.isNotBlank() },
                        song.durationMs.takeIf { it > 0L }?.let(::formatDuration)
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
        }
        ImportScoreRing(candidate)
    }
}

/** 匹配分画成一圈弧线，圈越满越像；文本里直接给了链接的不用打分 */
@Composable
internal fun ImportScoreRing(candidate: ImportMatchCandidate, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val tint = when (candidate.confidence) {
        ImportMatchConfidence.HIGH -> colors.primary
        ImportMatchConfidence.MEDIUM -> colors.tertiary
        ImportMatchConfidence.LOW -> ImportUncertainColor
    }
    val track = colors.onSurface.copy(alpha = 0.08f)
    val fraction = if (candidate.direct) 1f else candidate.score.coerceIn(0, 100) / 100f
    Box(modifier = modifier.size(40.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(40.dp).padding(2.dp)) {
            val stroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
            drawArc(track, startAngle = 0f, sweepAngle = 360f, useCenter = false, style = stroke)
            drawArc(tint, startAngle = -90f, sweepAngle = 360f * fraction, useCenter = false, style = stroke)
        }
        if (candidate.direct) {
            Icon(imageVector = Icons.Rounded.Link, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        } else {
            Text(
                text = candidate.score.toString(),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
                color = tint
            )
        }
    }
}
