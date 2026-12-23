package moe.ouom.neriplayer.ui.screen.playlist.sort

import moe.ouom.neriplayer.ui.screen.playlist.PlaylistSegmentedToggle
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistSortAction
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.getValue
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.animateColorAsState
import android.content.Context
import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.FormatListNumbered
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.SortByAlpha
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import moe.ouom.neriplayer.ui.screen.playlist.playlistReadableAccentColor
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import moe.ouom.neriplayer.data.local.library.localSongFileName
import moe.ouom.neriplayer.data.local.playlist.sort.PlaylistOrderMatch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortField
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortOrder
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet as ModalBottomSheet
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring
import moe.ouom.neriplayer.util.format.formatTotalDuration

@StringRes
internal fun LocalPlaylistSortField.labelRes(): Int = when (this) {
    LocalPlaylistSortField.CUSTOM -> AppR.string.playlist_sort_field_custom
    LocalPlaylistSortField.TITLE -> AppR.string.playlist_sort_field_title
    LocalPlaylistSortField.ARTIST -> AppR.string.playlist_sort_field_artist
    LocalPlaylistSortField.ALBUM -> AppR.string.playlist_sort_field_album
    LocalPlaylistSortField.TRACK_NUMBER -> AppR.string.playlist_sort_field_track_number
    LocalPlaylistSortField.FILE_NAME -> AppR.string.playlist_sort_field_file_name
    LocalPlaylistSortField.DURATION -> AppR.string.playlist_sort_field_duration
    LocalPlaylistSortField.DATE_ADDED -> AppR.string.playlist_sort_field_date_added
    LocalPlaylistSortField.PLAY_COUNT -> AppR.string.playlist_sort_field_play_count
    LocalPlaylistSortField.LISTEN_TIME -> AppR.string.playlist_sort_field_listen_time
    LocalPlaylistSortField.LAST_PLAYED -> AppR.string.playlist_sort_field_last_played
}

/** 方向文案跟着字段变化，"最多在前"比"降序"更容易理解 */
@StringRes
internal fun LocalPlaylistSortField.directionLabelRes(descending: Boolean): Int = when (this) {
    LocalPlaylistSortField.CUSTOM, LocalPlaylistSortField.TRACK_NUMBER ->
        if (descending) AppR.string.playlist_sort_direction_custom_desc else AppR.string.playlist_sort_direction_custom_asc
    LocalPlaylistSortField.TITLE, LocalPlaylistSortField.ARTIST, LocalPlaylistSortField.ALBUM,
    LocalPlaylistSortField.FILE_NAME ->
        if (descending) AppR.string.playlist_sort_direction_text_desc else AppR.string.playlist_sort_direction_text_asc
    LocalPlaylistSortField.DURATION ->
        if (descending) AppR.string.playlist_sort_direction_duration_desc else AppR.string.playlist_sort_direction_duration_asc
    LocalPlaylistSortField.DATE_ADDED ->
        if (descending) AppR.string.playlist_sort_direction_date_desc else AppR.string.playlist_sort_direction_date_asc
    LocalPlaylistSortField.PLAY_COUNT, LocalPlaylistSortField.LISTEN_TIME ->
        if (descending) AppR.string.playlist_sort_direction_count_desc else AppR.string.playlist_sort_direction_count_asc
    LocalPlaylistSortField.LAST_PLAYED ->
        if (descending) AppR.string.playlist_sort_direction_last_played_desc else AppR.string.playlist_sort_direction_last_played_asc
}

private fun LocalPlaylistSortField.icon(): ImageVector = when (this) {
    LocalPlaylistSortField.CUSTOM -> Icons.Outlined.DragHandle
    LocalPlaylistSortField.TITLE -> Icons.Outlined.SortByAlpha
    LocalPlaylistSortField.ARTIST -> Icons.Outlined.Person
    LocalPlaylistSortField.ALBUM -> Icons.Outlined.Album
    LocalPlaylistSortField.TRACK_NUMBER -> Icons.Outlined.FormatListNumbered
    LocalPlaylistSortField.FILE_NAME -> Icons.Outlined.AudioFile
    LocalPlaylistSortField.DURATION -> Icons.Outlined.Timer
    LocalPlaylistSortField.DATE_ADDED -> Icons.Outlined.CalendarToday
    LocalPlaylistSortField.PLAY_COUNT -> Icons.Outlined.Replay
    LocalPlaylistSortField.LISTEN_TIME -> Icons.Outlined.Headphones
    LocalPlaylistSortField.LAST_PLAYED -> Icons.Outlined.History
}

internal val PlaylistSongInfoFields = listOf(
    LocalPlaylistSortField.TITLE,
    LocalPlaylistSortField.ARTIST,
    LocalPlaylistSortField.ALBUM,
    LocalPlaylistSortField.TRACK_NUMBER,
    LocalPlaylistSortField.DURATION,
    LocalPlaylistSortField.DATE_ADDED
)

private val PlayStatsFields = listOf(
    LocalPlaylistSortField.PLAY_COUNT,
    LocalPlaylistSortField.LISTEN_TIME,
    LocalPlaylistSortField.LAST_PLAYED
)

/** 点已选中的字段等于切换方向，和主流播放器的习惯一致 */
internal fun nextLocalPlaylistSortOrder(
    current: LocalPlaylistSortOrder,
    tapped: LocalPlaylistSortField
): LocalPlaylistSortOrder =
    if (current.field == tapped) current.copy(descending = !current.descending)
    else LocalPlaylistSortOrder.defaultFor(tapped)

/** 行内标出排序依据；歌名、歌手已直接显示在行里，时长在行尾，不再重复 */
internal fun localPlaylistSortHint(
    context: Context,
    song: SongItem,
    field: LocalPlaylistSortField,
    stats: LocalPlaylistSongPlayStats?,
    albumOf: (SongItem) -> String,
    now: Long = System.currentTimeMillis()
): String? {
    val resources = context.resources
    val playStats = stats ?: LocalPlaylistSongPlayStats.Empty
    return when (field) {
        LocalPlaylistSortField.CUSTOM,
        LocalPlaylistSortField.TITLE,
        LocalPlaylistSortField.ARTIST,
        LocalPlaylistSortField.DURATION -> null
        LocalPlaylistSortField.ALBUM,
        LocalPlaylistSortField.TRACK_NUMBER -> albumOf(song).takeIf { it.isNotBlank() }
        LocalPlaylistSortField.FILE_NAME -> localSongFileName(song)
        LocalPlaylistSortField.DATE_ADDED -> song.playlistAddedAtMs().takeIf { it > 0L }?.let {
            DateUtils.formatDateTime(context, it, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NUMERIC_DATE)
        }
        LocalPlaylistSortField.PLAY_COUNT -> if (playStats.playCount <= 0) {
            resources.getString(AppR.string.playlist_sort_hint_never_played)
        } else {
            resources.getQuantityString(AppR.plurals.playlist_sort_hint_play_count, playStats.playCount, playStats.playCount)
        }
        LocalPlaylistSortField.LISTEN_TIME -> if (playStats.totalListenMs <= 0L) {
            resources.getString(AppR.string.playlist_sort_hint_never_played)
        } else {
            formatTotalDuration(context, playStats.totalListenMs)
        }
        LocalPlaylistSortField.LAST_PLAYED -> if (playStats.lastPlayedAt <= 0L) {
            resources.getString(AppR.string.playlist_sort_hint_never_played)
        } else {
            DateUtils.getRelativeTimeSpanString(
                playStats.lastPlayedAt.coerceAtMost(now), now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE
            ).toString()
        }
    }
}

/** 非默认排序时显示在播放栏下方，提醒列表不是歌单原顺序，并提供一键恢复 */
@Composable
internal fun LocalPlaylistSortStatusChip(
    order: LocalPlaylistSortOrder,
    onClick: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    resetDescription: String = stringResource(AppR.string.playlist_sort_reset)
) {
    val context = LocalContext.current
    val accent = playlistReadableAccentColor()
    val shape = RoundedCornerShape(50)
    val label = stringResource(
        AppR.string.playlist_sort_chip_label,
        stringResource(order.field.labelRes()),
        stringResource(order.field.directionLabelRes(order.descending))
    )
    Row(
        modifier = modifier
            .padding(start = 16.dp, end = 16.dp, bottom = 6.dp)
            .clip(shape)
            .background(accent.copy(alpha = 0.12f))
            .heightIn(min = 32.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .clickable(role = Role.Button) {
                    context.performHapticFeedback()
                    onClick()
                }
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.AutoMirrored.Outlined.Sort, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(
            imageVector = Icons.Outlined.Close,
            contentDescription = null,
            tint = accent,
            modifier = Modifier
                .clip(shape)
                .clickable(role = Role.Button) {
                    context.performHapticFeedback()
                    onReset()
                }
                .semantics { contentDescription = resetDescription }
                .padding(start = 4.dp, end = 10.dp, top = 6.dp, bottom = 6.dp)
                .size(16.dp)
        )
    }
}

/** 播放栏加上排序入口；按钮高亮和下面的提示条都表示现在不是 [defaultOrder] */
@Composable
internal fun PlaylistSortablePlaybackBar(
    order: LocalPlaylistSortOrder,
    defaultOrder: LocalPlaylistSortOrder,
    onOpenSheet: () -> Unit,
    onReset: () -> Unit,
    resetDescription: String = stringResource(AppR.string.playlist_sort_reset),
    playbackActions: @Composable (PlaylistSortAction) -> Unit
) {
    val label = stringResource(
        AppR.string.playlist_sort_chip_label,
        stringResource(order.field.labelRes()),
        stringResource(order.field.directionLabelRes(order.descending))
    )
    Column {
        playbackActions(
            PlaylistSortAction(
                contentDescription = stringResource(AppR.string.playlist_sort_content_description, label),
                active = order != defaultOrder,
                onClick = onOpenSheet
            )
        )
        AnimatedVisibility(
            visible = order != defaultOrder,
            enter = fadeIn(tween(160)) + expandVertically(tween(200)),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(180))
        ) {
            LocalPlaylistSortStatusChip(order, onClick = onOpenSheet, onReset = onReset, resetDescription = resetDescription)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LocalPlaylistSortSheet(
    sort: LocalPlaylistSortBinding,
    songs: List<SongItem>,
    canOrganize: Boolean,
    onDismissRequest: () -> Unit,
    songInfoFields: List<LocalPlaylistSortField> = PlaylistSongInfoFields
) {
    val order = sort.order
    val onOrderChange = sort.onOrderChange
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var importState by remember { mutableStateOf<PlaylistOrderImportState>(PlaylistOrderImportState.Idle) }
    // 关闭动画期间按钮仍可点，只放行第一次，避免同一份顺序被提交两次
    var dismissing by remember { mutableStateOf(false) }

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importState = PlaylistOrderImportState.Loading
        val snapshot = songs.toList()
        scope.launch { importState = loadPlaylistOrderImport(context, uri, snapshot) }
    }

    fun dismissThen(action: () -> Unit = {}) {
        if (dismissing) return
        dismissing = true
        scope.launch {
            runCatching { sheetState.hide() }
            onDismissRequest()
            action()
        }
    }

    fun select(field: LocalPlaylistSortField) {
        context.performHapticFeedback()
        onOrderChange(nextLocalPlaylistSortOrder(order, field))
    }

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 8.dp,
        scrimColor = Color.Black.copy(alpha = 0.46f),
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f))
        }
    ) {
        Column(
            modifier = Modifier
                .bottomSheetScrollGuard()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(AppR.string.playlist_sort_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )
                HapticTextButton(onClick = { dismissThen() }) {
                    Text(stringResource(AppR.string.playlist_sort_done), color = MaterialTheme.colorScheme.primary)
                }
            }
            Spacer(Modifier.height(8.dp))

            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SortCustomOrderTile(selected = order.field == LocalPlaylistSortField.CUSTOM) {
                    select(LocalPlaylistSortField.CUSTOM)
                }
                SortSectionLabel(stringResource(AppR.string.playlist_sort_section_song))
                SortFieldGrid(songInfoFields, order.field, ::select)
                SortSectionLabel(stringResource(AppR.string.playlist_sort_section_stats))
                SortFieldGrid(PlayStatsFields, order.field, ::select)
            }

            Spacer(Modifier.height(16.dp))
            SortDirectionToggle(order = order, onOrderChange = onOrderChange)

            Spacer(Modifier.height(8.dp))
            SortSectionLabel(
                stringResource(AppR.string.playlist_sort_section_organize),
                if (canOrganize) null else stringResource(AppR.string.playlist_sort_organize_unavailable)
            )
            SortOrganizeRow(
                icon = Icons.Outlined.Save,
                title = stringResource(AppR.string.playlist_sort_save_custom),
                summary = stringResource(
                    if (!sort.saveReady && order.field.usesPlaybackStats) AppR.string.playlist_sort_save_waiting_stats
                    else AppR.string.playlist_sort_save_custom_summary
                ),
                enabled = canOrganize && !order.isCustomOrder && sort.saveReady,
                onClick = { dismissThen(sort.onSaveAsCustomOrder) }
            )

            Spacer(Modifier.height(8.dp))
            // 导入只看歌名和歌手，不依赖播放统计，统计加载中也可以用
            PlaylistOrderImportSection(
                state = importState,
                enabled = canOrganize,
                onPickFile = { importPicker.launchOrShowUnavailable(context, PLAYLIST_ORDER_DOCUMENT_MIME_TYPES) },
                onApply = { match -> dismissThen { sort.onImportOrder(match) } }
            )
        }
    }
}

@Composable
private fun PlaylistOrderImportSection(
    state: PlaylistOrderImportState,
    enabled: Boolean,
    onPickFile: () -> Unit,
    onApply: (PlaylistOrderMatch) -> Unit
) {
    if (state !is PlaylistOrderImportState.Matched) {
        val summary = when (state) {
            PlaylistOrderImportState.Loading -> stringResource(AppR.string.playlist_sort_import_busy)
            is PlaylistOrderImportState.Failed -> state.formatArg?.let { stringResource(state.messageRes, it) }
                ?: stringResource(state.messageRes)
            else -> stringResource(AppR.string.playlist_sort_import_summary)
        }
        SortOrganizeRow(
            icon = Icons.Outlined.UploadFile,
            title = stringResource(AppR.string.playlist_sort_import_action),
            summary = summary,
            enabled = enabled && state != PlaylistOrderImportState.Loading,
            onClick = onPickFile
        )
        return
    }
    val match = state.match
    val matchedSummary = stringResource(
        AppR.string.playlist_sort_import_matched,
        match.matchedCount,
        match.unmatchedEntries.size
    )
    val unmatchedPreview = previewUnmatchedEntries(match.unmatchedEntries)
    val summary = if (unmatchedPreview.isEmpty()) {
        matchedSummary
    } else {
        val unmatchedSummary = stringResource(
            AppR.string.playlist_sort_import_unmatched,
            unmatchedPreview.joinToString("、")
        )
        "$matchedSummary · $unmatchedSummary"
    }
    SortOrganizeRow(
        icon = Icons.AutoMirrored.Outlined.PlaylistAdd,
        title = stringResource(AppR.string.playlist_sort_import_apply),
        summary = summary,
        enabled = enabled,
        onClick = { onApply(match) }
    )
    HapticTextButton(onClick = onPickFile, enabled = enabled) {
        Text(stringResource(AppR.string.playlist_sort_import_again))
    }
}

/**
 * 面板整体使用应用主题（开启动态取色时随当前播放歌曲变化），
 * 只用规范里成对设计的色调组合，保证对比度
 */
@Composable
private fun sortAccent(): Color = MaterialTheme.colorScheme.primary

@Composable
private fun SortSectionLabel(title: String, note: String? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 2.dp, start = 4.dp)
    ) {
        // 标题和说明字号不同，按基线对齐；按底边对齐时小字会显得往下沉
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.alignByBaseline()
        )
        if (note != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                note,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.alignByBaseline()
            )
        }
    }
}

private class SortTileColors(
    val container: Color,
    val content: Color,
    val icon: Color,
    val border: Color,
    val iconScale: Float
)

/** 选中态的底色、文字、描边一起渐变，图标带一点弹性放大，切换时不会生硬跳变 */
@Composable
private fun animatedSortTileColors(selected: Boolean): SortTileColors {
    val scheme = MaterialTheme.colorScheme
    val spec = tween<Color>(durationMillis = 220)
    val container by animateColorAsState(if (selected) scheme.primaryContainer else scheme.surfaceContainerHighest, spec, label = "tile-container")
    val content by animateColorAsState(if (selected) scheme.onPrimaryContainer else scheme.onSurface, spec, label = "tile-content")
    val icon by animateColorAsState(if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant, spec, label = "tile-icon")
    val border by animateColorAsState(if (selected) scheme.primary else Color.Transparent, spec, label = "tile-border")
    val iconScale by animateFloatAsState(
        targetValue = if (selected) 1.12f else 1f,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium),
        label = "tile-icon-scale"
    )
    return SortTileColors(container, content, icon, border, iconScale)
}

@Composable
private fun SortCustomOrderTile(selected: Boolean, onClick: () -> Unit) {
    val colors = animatedSortTileColors(selected)
    val content = colors.content
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.container)
            .border(1.5.dp, colors.border, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            LocalPlaylistSortField.CUSTOM.icon(),
            contentDescription = null,
            tint = colors.icon,
            modifier = Modifier.graphicsLayer {
                scaleX = colors.iconScale
                scaleY = colors.iconScale
            }
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(AppR.string.playlist_sort_field_custom), style = MaterialTheme.typography.titleSmall, color = content)
            Text(
                stringResource(AppR.string.playlist_sort_field_custom_summary),
                style = MaterialTheme.typography.bodySmall,
                color = content.copy(alpha = 0.7f)
            )
        }
    }
}

@Composable
private fun SortFieldGrid(
    fields: List<LocalPlaylistSortField>,
    selectedField: LocalPlaylistSortField,
    onSelect: (LocalPlaylistSortField) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        fields.chunked(SORT_GRID_COLUMNS).forEach { rowFields ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rowFields.forEach { field ->
                    SortFieldTile(
                        field = field,
                        selected = field == selectedField,
                        onClick = { onSelect(field) },
                        modifier = Modifier.weight(1f)
                    )
                }
                repeat(SORT_GRID_COLUMNS - rowFields.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun SortFieldTile(
    field: LocalPlaylistSortField,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = animatedSortTileColors(selected)
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(colors.container)
            .border(1.5.dp, colors.border, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            field.icon(),
            contentDescription = null,
            tint = colors.icon,
            modifier = Modifier
                .size(22.dp)
                .graphicsLayer {
                    scaleX = colors.iconScale
                    scaleY = colors.iconScale
                }
        )
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(field.labelRes()),
            style = MaterialTheme.typography.labelLarge,
            color = colors.content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun SortDirectionToggle(
    order: LocalPlaylistSortOrder,
    onOrderChange: (LocalPlaylistSortOrder) -> Unit
) {
    PlaylistSegmentedToggle(
        labels = listOf(
            stringResource(order.field.directionLabelRes(descending = false)),
            stringResource(order.field.directionLabelRes(descending = true))
        ),
        selectedIndex = if (order.descending) 1 else 0,
        onSelect = { index -> onOrderChange(order.copy(descending = index == 1)) }
    )
}

@Composable
private fun SortOrganizeRow(
    icon: ImageVector,
    title: String,
    summary: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(18.dp)
    val alpha = if (enabled) 1f else 0.38f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = sortAccent().copy(alpha = alpha))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha)
            )
        }
    }
}

private const val SORT_GRID_COLUMNS = 3
