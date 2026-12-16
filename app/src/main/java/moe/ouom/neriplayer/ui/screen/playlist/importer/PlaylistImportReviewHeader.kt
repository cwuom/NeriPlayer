package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.PlaylistRemove
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.component.common.NeriChoiceChip
import moe.ouom.neriplayer.ui.component.common.NeriSwitch
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportFilter
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportStage
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportSummary
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportUiState

/** 歌单名直接写在页面最上面，像标题一样大，点一下就能改 */
@Composable
internal fun ImportNameEditor(
    state: PlaylistImportUiState,
    onNameChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val underline by animateColorAsState(
        targetValue = if (focused) colors.primary else colors.outlineVariant,
        label = "playlist-import-name-underline"
    )
    val nameStyle = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(AppR.string.playlist_import_name_label),
            style = MaterialTheme.typography.labelLarge,
            color = colors.onSurfaceVariant
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = state.playlistName,
                onValueChange = onNameChange,
                modifier = Modifier.weight(1f),
                singleLine = true,
                textStyle = nameStyle.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                interactionSource = interaction,
                decorationBox = { innerTextField ->
                    Box {
                        if (state.playlistName.isEmpty()) {
                            Text(
                                text = stringResource(AppR.string.playlist_import_default_name),
                                style = nameStyle,
                                color = colors.onSurfaceVariant.copy(alpha = 0.5f),
                                maxLines = 1
                            )
                        }
                        innerTextField()
                    }
                }
            )
            Icon(
                imageVector = Icons.Rounded.Edit,
                contentDescription = null,
                tint = if (focused) colors.primary else colors.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
        Box(modifier = Modifier.fillMaxWidth().height(if (focused) 2.dp else 1.dp).background(underline))
        Text(
            text = stringResource(
                if (state.appendsToExisting) {
                    AppR.string.playlist_import_name_append
                } else {
                    AppR.string.playlist_import_name_new
                }
            ),
            style = MaterialTheme.typography.bodySmall,
            color = if (state.appendsToExisting) colors.tertiary else colors.onSurfaceVariant
        )
    }
}

/** 匹配进度和结果分布：一条按来源着色的比例条，下面三块数字 */
@Composable
internal fun ImportMatchOverview(
    state: PlaylistImportUiState,
    summary: PlaylistImportSummary,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val matching = state.stage == PlaylistImportStage.MATCHING
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (matching) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = stringResource(
                    if (matching) AppR.string.playlist_import_matching else AppR.string.playlist_import_review_ready
                ),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = if (matching) {
                    stringResource(AppR.string.playlist_import_count_progress, state.progress.done, state.progress.total)
                } else {
                    pluralStringResource(AppR.plurals.playlist_import_song_count, summary.total, summary.total)
                },
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = colors.onSurfaceVariant
            )
        }
        ImportDistributionBar(summary)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(
                count = summary.neteaseFound,
                label = stringResource(AppR.string.playlist_import_source_netease),
                tint = ImportNeteaseColor
            )
            StatTile(
                count = summary.bilibiliFound,
                label = stringResource(AppR.string.playlist_import_source_bilibili),
                tint = ImportBilibiliColor
            )
            StatTile(
                count = summary.unmatched,
                label = stringResource(AppR.string.playlist_import_stat_unmatched),
                tint = colors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ImportDistributionBar(summary: PlaylistImportSummary) {
    val colors = MaterialTheme.colorScheme
    val total = summary.total.coerceAtLeast(1).toFloat()
    val netease by animateFloatAsState(summary.neteaseFound / total, label = "playlist-import-bar-netease")
    val bilibili by animateFloatAsState(summary.bilibiliFound / total, label = "playlist-import-bar-bilibili")
    val unmatched by animateFloatAsState(summary.unmatched / total, label = "playlist-import-bar-unmatched")
    val neutral = colors.onSurfaceVariant.copy(alpha = 0.45f)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(CircleShape)
            .background(colors.onSurface.copy(alpha = 0.07f))
    ) {
        val gap = 2.dp.toPx()
        var x = 0f
        listOf(netease to ImportNeteaseColor, bilibili to ImportBilibiliColor, unmatched to neutral)
            .forEach { (fraction, color) ->
                val width = size.width * fraction
                if (width > 0.5f) {
                    drawRect(color, Offset(x, 0f), Size((width - gap).coerceAtLeast(1f), size.height))
                    x += width
                }
            }
    }
}

@Composable
private fun RowScope.StatTile(count: Int, label: String, tint: Color) {
    val shown by animateIntAsState(count, label = "playlist-import-stat")
    Column(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(20.dp))
            .background(tint.copy(alpha = 0.10f))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = shown.toString(),
            style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Bold,
            color = tint
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

@Composable
internal fun ImportLyricsToggle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(colors.onSurface.copy(alpha = 0.045f))
            // 整行是一个开关：读屏读到的是「补齐歌词，开关，已开启」，而不是一个没名字的开关
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Rounded.Lyrics,
            contentDescription = null,
            tint = colors.primary,
            modifier = Modifier.size(22.dp)
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = stringResource(AppR.string.playlist_import_fetch_lyrics),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = stringResource(AppR.string.playlist_import_fetch_lyrics_hint),
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant
            )
        }
        NeriSwitch(checked = checked, onCheckedChange = null)
    }
}

@Composable
internal fun ImportNotices(state: PlaylistImportUiState, modifier: Modifier = Modifier) {
    val error = MaterialTheme.colorScheme.error
    val problems = state.failedLinkCount + state.missingRemoteCount + state.truncatedLinkCount +
        state.neteaseUnavailableCount
    if (problems == 0) return
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(error.copy(alpha = 0.09f))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (state.failedLinkCount > 0) {
            ImportIconLine(
                icon = Icons.Rounded.LinkOff,
                text = pluralStringResource(
                    AppR.plurals.playlist_import_notice_links_failed,
                    state.failedLinkCount,
                    state.failedLinkCount
                ),
                tint = error
            )
        }
        if (state.missingRemoteCount > 0) {
            ImportIconLine(
                icon = Icons.Rounded.ErrorOutline,
                text = pluralStringResource(
                    AppR.plurals.playlist_import_notice_remote_missing,
                    state.missingRemoteCount,
                    state.missingRemoteCount
                ),
                tint = error
            )
        }
        if (state.truncatedLinkCount > 0) {
            ImportIconLine(
                icon = Icons.Rounded.PlaylistRemove,
                text = pluralStringResource(
                    AppR.plurals.playlist_import_truncated_count,
                    state.truncatedLinkCount,
                    state.truncatedLinkCount
                ),
                tint = error
            )
        }
        if (state.neteaseUnavailableCount > 0) {
            ImportIconLine(
                icon = Icons.Rounded.CloudOff,
                text = pluralStringResource(
                    AppR.plurals.playlist_import_notice_netease_unavailable,
                    state.neteaseUnavailableCount,
                    state.neteaseUnavailableCount
                ),
                tint = error
            )
        }
    }
}

/** 歌曲列表的小标题、全选开关和筛选条 */
@Composable
internal fun ImportTracksHeader(
    filter: PlaylistImportFilter,
    summary: PlaylistImportSummary,
    showBulkActions: Boolean,
    onFilterChange: (PlaylistImportFilter) -> Unit,
    onSetAll: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val pagePadding = NeriDesign.tokens.pageHorizontalPadding
    val chips = listOf(
        PlaylistImportFilter.ALL to stringResource(AppR.string.playlist_import_filter_all, summary.total),
        PlaylistImportFilter.MATCHED to stringResource(AppR.string.playlist_import_filter_matched, summary.matched),
        PlaylistImportFilter.UNCERTAIN to
            stringResource(AppR.string.playlist_import_filter_uncertain, summary.uncertain),
        PlaylistImportFilter.UNMATCHED to
            stringResource(AppR.string.playlist_import_filter_unmatched, summary.unmatched)
    )
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = pagePadding, end = pagePadding - 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(AppR.string.playlist_import_section_tracks),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (showBulkActions) {
                HapticTextButton(onClick = { onSetAll(true) }) {
                    Text(stringResource(AppR.string.playlist_import_select_all))
                }
                HapticTextButton(onClick = { onSetAll(false) }) {
                    Text(stringResource(AppR.string.playlist_import_select_none))
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = pagePadding),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            chips.forEach { (value, label) ->
                NeriChoiceChip(selected = filter == value, onClick = { onFilterChange(value) }, label = label)
            }
        }
    }
}
