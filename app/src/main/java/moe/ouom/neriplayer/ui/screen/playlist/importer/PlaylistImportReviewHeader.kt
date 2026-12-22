package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lyrics
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.component.common.NeriChoiceChip
import moe.ouom.neriplayer.ui.component.common.NeriSwitch
import moe.ouom.neriplayer.ui.component.common.RollingText
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportFilter
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportStage
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportSummary
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportUiState

/** 歌单名写成标题大小，直接点按修改 */
@Composable
internal fun ImportNameEditor(
    state: PlaylistImportUiState,
    onNameChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val label = stringResource(AppR.string.playlist_import_name_label)
    val nameStyle = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = label, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = state.playlistName,
                onValueChange = onNameChange,
                modifier = Modifier.weight(1f).semantics { contentDescription = label },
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
        FocusUnderline(focused)
        Text(
            text = stringResource(
                if (state.appendsToExisting) AppR.string.playlist_import_name_append else AppR.string.playlist_import_name_new
            ),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant
        )
    }
}

/** 聚焦时主题色从左往右描过去 */
@Composable
private fun FocusUnderline(focused: Boolean) {
    val colors = MaterialTheme.colorScheme
    val progress by animateFloatAsState(
        targetValue = if (focused) 1f else 0f,
        animationSpec = NeriMotion.smooth(),
        label = "playlist-import-name-underline"
    )
    val track = colors.outlineVariant
    Canvas(modifier = Modifier.fillMaxWidth().height(2.dp)) {
        drawRect(track, Offset(0f, size.height / 2f), Size(size.width, size.height / 2f))
        drawRect(colors.primary, size = Size(size.width * progress.coerceIn(0f, 1f), size.height))
    }
}

/** 匹配进度、按来源着色的比例条和三块数字。数字块同时也是筛选入口 */
@Composable
internal fun ImportMatchOverview(
    state: PlaylistImportUiState,
    summary: PlaylistImportSummary,
    onFilterChange: (PlaylistImportFilter) -> Unit,
    modifier: Modifier = Modifier
) {
    val tiles = listOf(
        Triple(PlaylistImportFilter.NETEASE, summary.neteaseFound, ImportNeteaseColor),
        Triple(PlaylistImportFilter.BILIBILI, summary.bilibiliFound, ImportBilibiliColor),
        Triple(PlaylistImportFilter.UNMATCHED, summary.unmatched, MaterialTheme.colorScheme.onSurfaceVariant)
    )
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        MatchStatusLine(state, summary)
        ImportDistributionBar(summary = summary, filter = state.filter)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            tiles.forEach { (filter, count, tint) ->
                val selected = state.filter == filter
                ImportSourceTile(
                    count = count,
                    label = filter.label(),
                    tint = tint,
                    selected = selected,
                    onClick = { onFilterChange(if (selected) PlaylistImportFilter.ALL else filter) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun MatchStatusLine(state: PlaylistImportUiState, summary: PlaylistImportSummary) {
    val matching = state.stage == PlaylistImportStage.MATCHING
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        MatchStatusMark(matching)
        AnimatedContent(
            targetState = matching,
            transitionSpec = { fadeIn(tween(220, delayMillis = 60)).togetherWith(fadeOut(tween(110))) },
            modifier = Modifier.weight(1f),
            label = "playlist-import-match-status"
        ) { running ->
            Text(
                text = stringResource(
                    if (running) AppR.string.playlist_import_matching else AppR.string.playlist_import_review_ready
                ),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
        }
        RollingText(
            text = if (matching) {
                stringResource(AppR.string.playlist_import_count_progress, state.progress.done, state.progress.total)
            } else {
                pluralStringResource(AppR.plurals.playlist_import_song_count, summary.total, summary.total)
            },
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 匹配时转圈，匹配完圈里铺满主题色，再画出对勾 */
@Composable
private fun MatchStatusMark(matching: Boolean) {
    val colors = MaterialTheme.colorScheme
    val fill by animateFloatAsState(if (matching) 0f else 1f, NeriMotion.bouncy(), label = "playlist-import-status-fill")
    val stroke by animateFloatAsState(
        targetValue = if (matching) 0f else 1f,
        animationSpec = if (matching) tween(90) else tween(300, delayMillis = 140, easing = NeriMotion.Emphasized),
        label = "playlist-import-status-stroke"
    )
    Box(modifier = Modifier.size(18.dp), contentAlignment = Alignment.Center) {
        if (matching) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        Canvas(Modifier.size(18.dp)) {
            if (fill > 0f) drawCircle(colors.primary, radius = size.minDimension / 2f * fill)
            drawImportCheckMark(colors.onPrimary, stroke)
        }
    }
}

@Composable
internal fun ImportLyricsToggle(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(colors.onSurface.copy(alpha = 0.045f))
            // 整行是一个开关，读屏能读到名称和状态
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
    val notices = listOf(
        AppR.plurals.playlist_import_notice_links_failed to state.failedLinkCount,
        AppR.plurals.playlist_import_notice_remote_missing to state.missingRemoteCount,
        AppR.plurals.playlist_import_truncated_count to state.truncatedLinkCount,
        AppR.plurals.playlist_import_notice_netease_unavailable to state.neteaseUnavailableCount
    ).filter { it.second > 0 }
    if (notices.isEmpty()) return
    val error = MaterialTheme.colorScheme.error
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(error.copy(alpha = 0.09f))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        notices.forEach { (text, count) ->
            Text(
                text = pluralStringResource(text, count, count),
                style = MaterialTheme.typography.bodySmall,
                color = error
            )
        }
    }
}

/** 歌曲列表的小标题、全选和筛选条 */
@Composable
internal fun ImportTracksHeader(
    filter: PlaylistImportFilter,
    summary: PlaylistImportSummary,
    showBulkActions: Boolean,
    onFilterChange: (PlaylistImportFilter) -> Unit,
    onSetAll: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(start = ImportPagePadding, end = ImportPagePadding - 8.dp),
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
                .padding(horizontal = ImportPagePadding),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PlaylistImportFilter.entries.forEach { value ->
                NeriChoiceChip(
                    selected = filter == value,
                    onClick = { onFilterChange(value) },
                    label = "${value.label()} ${value.count(summary)}"
                )
            }
        }
    }
}

@Composable
private fun PlaylistImportFilter.label(): String = stringResource(
    when (this) {
        PlaylistImportFilter.ALL -> AppR.string.playlist_import_filter_all
        PlaylistImportFilter.NETEASE -> AppR.string.playlist_import_source_netease
        PlaylistImportFilter.BILIBILI -> AppR.string.playlist_import_source_bilibili
        PlaylistImportFilter.UNCERTAIN -> AppR.string.playlist_import_filter_uncertain
        PlaylistImportFilter.UNMATCHED -> AppR.string.playlist_import_filter_unmatched
    }
)

private fun PlaylistImportFilter.count(summary: PlaylistImportSummary): Int = when (this) {
    PlaylistImportFilter.ALL -> summary.total
    PlaylistImportFilter.NETEASE -> summary.neteaseFound
    PlaylistImportFilter.BILIBILI -> summary.bilibiliFound
    PlaylistImportFilter.UNCERTAIN -> summary.uncertain
    PlaylistImportFilter.UNMATCHED -> summary.unmatched
}
