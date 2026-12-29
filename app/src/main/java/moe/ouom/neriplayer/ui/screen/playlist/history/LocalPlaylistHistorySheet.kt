package moe.ouom.neriplayer.ui.screen.playlist.history

import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.PaddingValues
import moe.ouom.neriplayer.common.logging.NPLogger
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.material.icons.filled.Check
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.Spring
import androidx.compose.foundation.border
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistSegmentedToggle
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import android.content.res.Resources
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.MoveDown
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.BottomSheetDefaults
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryAction
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryEntry
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryRevertResult
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryRevertStatus
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistorySummary
import moe.ouom.neriplayer.data.playlist.history.selectLocalPlaylistRollbackEntries
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet as ModalBottomSheet
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 来源与类型是两个独立维度，筛选时取交集 */
internal enum class LocalPlaylistHistorySourceFilter { ALL, LOCAL, SYNC }

internal enum class LocalPlaylistHistoryCategory { PLAYLIST, SONGS, ORDER, IMPORT, UNDO }

internal fun LocalPlaylistHistoryAction.category(): LocalPlaylistHistoryCategory = when (this) {
    LocalPlaylistHistoryAction.CREATE, LocalPlaylistHistoryAction.DELETE, LocalPlaylistHistoryAction.RENAME ->
        LocalPlaylistHistoryCategory.PLAYLIST
    LocalPlaylistHistoryAction.ADD_SONGS, LocalPlaylistHistoryAction.REMOVE_SONGS,
    LocalPlaylistHistoryAction.SYNC_SOURCES, LocalPlaylistHistoryAction.EDIT ->
        LocalPlaylistHistoryCategory.SONGS
    LocalPlaylistHistoryAction.REORDER, LocalPlaylistHistoryAction.INSERT,
    LocalPlaylistHistoryAction.APPLY_SORT, LocalPlaylistHistoryAction.SHUFFLE -> LocalPlaylistHistoryCategory.ORDER
    LocalPlaylistHistoryAction.IMPORT_SCAN, LocalPlaylistHistoryAction.IMPORT_BACKUP -> LocalPlaylistHistoryCategory.IMPORT
    LocalPlaylistHistoryAction.UNDO, LocalPlaylistHistoryAction.ROLLBACK -> LocalPlaylistHistoryCategory.UNDO
}

internal fun filterLocalPlaylistHistory(
    summaries: List<LocalPlaylistHistorySummary>,
    source: LocalPlaylistHistorySourceFilter,
    category: LocalPlaylistHistoryCategory?
): List<LocalPlaylistHistorySummary> = summaries.filter { summary ->
    val sourceMatches = when (source) {
        LocalPlaylistHistorySourceFilter.ALL -> true
        LocalPlaylistHistorySourceFilter.LOCAL -> !summary.fromSync
        LocalPlaylistHistorySourceFilter.SYNC -> summary.fromSync
    }
    sourceMatches && (category == null || summary.action.category() == category)
}

private sealed interface PendingHistoryConfirm {
    class Rollback(val summary: LocalPlaylistHistorySummary, val steps: Int) : PendingHistoryConfirm
    /** [target] 是实际要撤销的记录；重做时它是撤销 [rowId] 那一行的记录 */
    class UndoCreate(
        val target: LocalPlaylistHistorySummary,
        val rowId: Long,
        val redo: Boolean,
        val name: String,
        val playlistCount: Int,
        val songCount: Int
    ) : PendingHistoryConfirm
    data object Clear : PendingHistoryConfirm
}

private sealed interface HistoryListItem {
    val key: String
    class Day(val label: String) : HistoryListItem {
        override val key: String = "day:$label"
    }
    class Entry(val summary: LocalPlaylistHistorySummary) : HistoryListItem {
        override val key: String = "entry:${summary.id}"
    }
}

/**
 * 本地歌单操作记录
 *
 * playlistId 为空时显示全部记录（包括已删除的歌单），否则只显示与该歌单有关的操作
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LocalPlaylistHistorySheet(
    playlistId: Long?,
    onDismissRequest: () -> Unit
) {
    // 面板整体使用应用主题（开启动态取色时随当前播放歌曲变化），只用规范里成对的色调保证对比度
    val accent = MaterialTheme.colorScheme.primary
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberStorageSafeScope()
    val repository = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val history = repository.history ?: return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val allSummaries by history.summaries.collectAsStateWithLifecycle()
    val summaries = remember(allSummaries, playlistId) {
        if (playlistId == null) allSummaries else allSummaries.filter { playlistId in it.playlistIds }
    }
    var sourceFilter by remember { mutableStateOf(LocalPlaylistHistorySourceFilter.ALL) }
    var categoryFilter by remember { mutableStateOf<LocalPlaylistHistoryCategory?>(null) }
    val sourceScoped = remember(summaries, sourceFilter) { filterLocalPlaylistHistory(summaries, sourceFilter, null) }
    val categoryCounts = remember(sourceScoped) { sourceScoped.groupingBy { it.action.category() }.eachCount() }
    // 切换来源后原来选的类型可能已经没有记录，自动回到全部
    val effectiveCategory = categoryFilter?.takeIf { (categoryCounts[it] ?: 0) > 0 }
    val filtered = remember(sourceScoped, effectiveCategory) {
        filterLocalPlaylistHistory(sourceScoped, LocalPlaylistHistorySourceFilter.ALL, effectiveCategory)
    }
    val revertedIds = remember(allSummaries, playlistId) { effectivelyRevertedIds(allSummaries, playlistId) }
    val summariesById = remember(allSummaries) { allSummaries.associateBy { it.id } }
    val listItems = remember(filtered) { groupHistoryByDay(filtered, resources) }
    var expandedId by remember { mutableStateOf<Long?>(null) }
    var busyId by remember { mutableStateOf<Long?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var pendingConfirm by remember { mutableStateOf<PendingHistoryConfirm?>(null) }
    LaunchedEffect(message) {
        if (message != null) {
            delay(MESSAGE_VISIBLE_MS)
            message = null
        }
    }

    fun run(id: Long, block: suspend () -> LocalPlaylistHistoryRevertResult) {
        if (busyId != null) return
        busyId = id
        scope.launch {
            val result = runCatching { block() }.logFailure("PlaylistHistory") { "Revert playlist history failed: entry=$id" }.getOrNull()
            busyId = null
            message = resources.getString(
                when (result?.status) {
                    LocalPlaylistHistoryRevertStatus.DONE -> AppR.string.playlist_history_result_done
                    LocalPlaylistHistoryRevertStatus.PARTIAL -> AppR.string.playlist_history_result_partial
                    LocalPlaylistHistoryRevertStatus.NOTHING_TO_DO -> AppR.string.playlist_history_result_nothing
                    LocalPlaylistHistoryRevertStatus.UNREADABLE -> AppR.string.playlist_history_result_unreadable
                    else -> AppR.string.playlist_history_result_missing
                }
            )
        }
    }

    /**
     * 撤销 [target] 会删除它新出现的歌单（新建、备份导入、恢复删除），有内容或涉及多个歌单时先确认；
     * 重做一次删除就是撤销那次恢复，同样要确认。歌单视图里只算本歌单
     */
    fun revertWithConfirm(target: LocalPlaylistHistorySummary, rowId: Long, redo: Boolean) {
        val doomed = playlistsDeletedByRevert(target, playlistId, repository.playlists.value)
        val songCount = doomed.sumOf { it.songs.size }
        if (doomed.size > 1 || songCount > 0) {
            pendingConfirm = PendingHistoryConfirm.UndoCreate(target, rowId, redo, doomed.first().name, doomed.size, songCount)
            return
        }
        // 在单个歌单的视图里只撤销这个歌单的部分，共享记录里的其他歌单不受影响
        run(rowId) { repository.undoHistoryEntry(target.id, playlistId) }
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
        val maxListHeight = (LocalConfiguration.current.screenHeightDp * 0.78f).dp
        val density = LocalDensity.current
        // 列表区只增不减：切换筛选后条目变少时保持原高度，面板不会忽上忽下
        var listMinHeight by remember { mutableStateOf(0.dp) }
        val trackListHeight = Modifier.onSizeChanged { size ->
            val height = with(density) { size.height.toDp() }
            if (height > listMinHeight) listMinHeight = height.coerceAtMost(maxListHeight)
        }
        Column(Modifier.padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(AppR.string.playlist_history_title), style = MaterialTheme.typography.titleLarge)
                    val countText = pluralStringResource(AppR.plurals.playlist_history_count, summaries.size, summaries.size)
                    val sizeText = Formatter.formatShortFileSize(context, summaries.sumOf { it.sizeBytes })
                    Text(
                        stringResource(AppR.string.playlist_history_subtitle, "$countText · $sizeText"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (summaries.isNotEmpty()) {
                    HapticTextButton(onClick = { pendingConfirm = PendingHistoryConfirm.Clear }) {
                        Text(stringResource(AppR.string.playlist_history_clear), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            AnimatedVisibility(
                visible = message != null,
                enter = fadeIn(tween(160)) + expandVertically(tween(200)),
                exit = fadeOut(tween(160)) + shrinkVertically(tween(200))
            ) {
                Text(
                    text = message.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier
                        .padding(top = 10.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
            Spacer(Modifier.height(10.dp))
            if (summaries.isNotEmpty()) {
                HistorySourceToggle(selected = sourceFilter, onSelect = { sourceFilter = it })
                Spacer(Modifier.height(8.dp))
                HistoryCategoryChips(
                    counts = categoryCounts,
                    total = sourceScoped.size,
                    selected = effectiveCategory,
                    onSelect = { categoryFilter = it }
                )
                Spacer(Modifier.height(4.dp))
            }
            if (summaries.isEmpty()) {
                HistoryEmptyState()
            } else if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = listMinHeight)
                        .then(trackListHeight),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Text(
                        stringResource(AppR.string.playlist_history_filter_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp)
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .heightIn(min = listMinHeight, max = maxListHeight)
                        .then(trackListHeight),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(listItems, key = { it.key }, contentType = { it::class }) { item ->
                        when (item) {
                            is HistoryListItem.Day -> Text(
                                item.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .animateItem(fadeInSpec = historyFadeIn, placementSpec = historyPlacement, fadeOutSpec = null)
                                    .padding(start = 4.dp, top = 8.dp)
                            )
                            is HistoryListItem.Entry -> {
                                val summary = item.summary
                                val rollbackSteps = remember(allSummaries, summary.id, playlistId) {
                                    selectLocalPlaylistRollbackEntries(allSummaries, summary.id, playlistId).size
                                }
                                HistoryRow(
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = historyFadeIn,
                                        placementSpec = historyPlacement,
                                        fadeOutSpec = null
                                    ),
                                    summary = summary,
                                    title = historyTitle(resources, summary, summariesById),
                                    accent = accent,
                                    reverted = summary.id in revertedIds,
                                    canRedo = summary.revertingEntryFor(playlistId) != null,
                                    showPlaylistName = playlistId == null,
                                    expanded = expandedId == summary.id,
                                    busy = busyId == summary.id,
                                    enabled = busyId == null,
                                    rollbackSteps = rollbackSteps,
                                    loadEntry = { history.load(summary.id) },
                                    currentSongNames = {
                                        currentSongNamesByKey(repository.playlists.value, summary.playlistIds)
                                    },
                                    onToggle = { expandedId = if (expandedId == summary.id) null else summary.id },
                                    onUndo = { revertWithConfirm(summary, summary.id, redo = false) },
                                    onRedo = {
                                        val byId = summary.revertingEntryFor(playlistId) ?: return@HistoryRow
                                        val by = summariesById[byId]
                                        // 单歌单视图里的重做只作用于本歌单，与撤销的范围一致；撤销记录已被淘汰时照常执行，如实报告失效
                                        if (by == null) run(summary.id) { repository.undoHistoryEntry(byId, playlistId) }
                                        else revertWithConfirm(by, summary.id, redo = true)
                                    },
                                    onRollback = { pendingConfirm = PendingHistoryConfirm.Rollback(summary, rollbackSteps) }
                                )
                            }
                        }
                    }
                    item(key = "bottom_spacer") { Spacer(Modifier.height(16.dp)) }
                }
            }
        }
    }

    pendingConfirm?.let { confirm ->
        val (title, text) = when (confirm) {
            is PendingHistoryConfirm.Rollback -> stringResource(AppR.string.playlist_history_rollback_confirm_title) to
                pluralStringResource(AppR.plurals.playlist_history_rollback_confirm_message, confirm.steps, confirm.steps)
            is PendingHistoryConfirm.UndoCreate -> stringResource(
                if (confirm.redo) AppR.string.playlist_history_redo_delete_title else AppR.string.playlist_history_undo_create_title
            ) to
                if (confirm.playlistCount > 1) {
                    pluralStringResource(
                        if (confirm.redo) AppR.plurals.playlist_history_redo_delete_many_message
                        else AppR.plurals.playlist_history_undo_create_many_message,
                        confirm.songCount,
                        confirm.songCount,
                        confirm.name,
                        confirm.playlistCount
                    )
                } else {
                    pluralStringResource(
                        if (confirm.redo) AppR.plurals.playlist_history_redo_delete_message
                        else AppR.plurals.playlist_history_undo_create_message,
                        confirm.songCount,
                        confirm.songCount,
                        confirm.name
                    )
                }
            PendingHistoryConfirm.Clear -> stringResource(AppR.string.playlist_history_clear_confirm_title) to
                stringResource(
                    if (playlistId == null) AppR.string.playlist_history_clear_confirm_message
                    else AppR.string.playlist_history_clear_playlist_confirm_message
                )
        }
        AlertDialog(
            onDismissRequest = { pendingConfirm = null },
            title = { Text(title) },
            text = { DialogMessage(text) },
            confirmButton = {
                HapticTextButton(onClick = {
                    pendingConfirm = null
                    when (confirm) {
                        is PendingHistoryConfirm.Rollback ->
                            run(confirm.summary.id) { repository.rollbackHistoryBefore(confirm.summary.id, playlistId) }
                        is PendingHistoryConfirm.UndoCreate ->
                            run(confirm.rowId) { repository.undoHistoryEntry(confirm.target.id, playlistId) }
                        PendingHistoryConfirm.Clear -> scope.launch {
                            try {
                                history.clear(playlistId)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                NPLogger.w("PlaylistHistory", "clear failed", error)
                                message = resources.getString(AppR.string.playlist_history_clear_failed)
                            }
                        }
                    }
                }) { Text(stringResource(AppR.string.playlist_history_confirm)) }
            },
            dismissButton = {
                HapticTextButton(onClick = { pendingConfirm = null }) {
                    Text(stringResource(CoreCommonR.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun HistorySourceToggle(
    selected: LocalPlaylistHistorySourceFilter,
    onSelect: (LocalPlaylistHistorySourceFilter) -> Unit
) {
    PlaylistSegmentedToggle(
        labels = listOf(
            stringResource(AppR.string.playlist_history_filter_all),
            stringResource(AppR.string.playlist_history_source_local),
            stringResource(AppR.string.playlist_history_source_sync)
        ),
        selectedIndex = selected.ordinal,
        onSelect = { index -> onSelect(LocalPlaylistHistorySourceFilter.entries[index]) }
    )
}

@Composable
internal fun HistoryCategoryChips(
    counts: Map<LocalPlaylistHistoryCategory, Int>,
    total: Int,
    selected: LocalPlaylistHistoryCategory?,
    onSelect: (LocalPlaylistHistoryCategory?) -> Unit
) {
    val labels = mapOf(
        LocalPlaylistHistoryCategory.PLAYLIST to stringResource(AppR.string.playlist_history_category_playlist),
        LocalPlaylistHistoryCategory.SONGS to stringResource(AppR.string.playlist_history_category_songs),
        LocalPlaylistHistoryCategory.ORDER to stringResource(AppR.string.playlist_history_category_order),
        LocalPlaylistHistoryCategory.IMPORT to stringResource(AppR.string.playlist_history_category_import),
        LocalPlaylistHistoryCategory.UNDO to stringResource(AppR.string.playlist_history_category_undo)
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        HistoryChip(
            label = stringResource(AppR.string.playlist_history_chip_count, stringResource(AppR.string.playlist_history_filter_all), total),
            selected = selected == null,
            onClick = { onSelect(null) }
        )
        // 只列出有记录的类型，避免一排点了也是空的筛选
        LocalPlaylistHistoryCategory.entries.filter { (counts[it] ?: 0) > 0 }.forEach { category ->
            HistoryChip(
                label = stringResource(AppR.string.playlist_history_chip_count, labels.getValue(category), counts.getValue(category)),
                selected = selected == category,
                onClick = { onSelect(category) }
            )
        }
    }
}

@Composable
internal fun HistoryChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    val scheme = MaterialTheme.colorScheme
    // 选中用实心主色加勾选标记，未选中只有描边，两种状态一眼就能分清
    val container by animateColorAsState(if (selected) scheme.primary else Color.Transparent, tween(220), label = "chip-container")
    val content by animateColorAsState(if (selected) scheme.onPrimary else scheme.onSurfaceVariant, tween(220), label = "chip-content")
    val outline by animateColorAsState(if (selected) scheme.primary else scheme.outlineVariant, tween(220), label = "chip-outline")
    Row(
        modifier = Modifier
            .clip(shape)
            .background(container)
            .border(1.dp, outline, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .animateContentSize(spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow))
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selected) {
            Icon(Icons.Filled.Check, contentDescription = null, tint = content, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(text = label, style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1)
    }
}

@Composable
private fun HistoryEmptyState() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 40.dp, horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            Icons.Outlined.History,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(40.dp)
        )
        Spacer(Modifier.height(12.dp))
        Text(stringResource(AppR.string.playlist_history_empty_title), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(AppR.string.playlist_history_empty_message),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun HistoryRow(
    modifier: Modifier,
    summary: LocalPlaylistHistorySummary,
    title: String,
    accent: Color,
    reverted: Boolean,
    canRedo: Boolean,
    showPlaylistName: Boolean,
    expanded: Boolean,
    busy: Boolean,
    enabled: Boolean,
    rollbackSteps: Int,
    loadEntry: suspend () -> LocalPlaylistHistoryEntry?,
    currentSongNames: () -> Map<String, String>,
    onToggle: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onRollback: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scheme = MaterialTheme.colorScheme
    val tone = when (summary.action) {
        LocalPlaylistHistoryAction.DELETE, LocalPlaylistHistoryAction.REMOVE_SONGS -> scheme.error
        LocalPlaylistHistoryAction.UNDO, LocalPlaylistHistoryAction.ROLLBACK -> scheme.onSurfaceVariant
        else -> accent
    }
    // 撤销后整行淡出到半透明，重做后再淡入
    val contentAlpha by animateFloatAsState(if (reverted) 0.55f else 1f, tween(240), label = "history-reverted")
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(scheme.surfaceContainerHighest)
            .clickable(role = Role.Button, onClick = onToggle)
            .animateContentSize(tween(200))
            .padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(tone.copy(alpha = 0.14f * contentAlpha)),
                contentAlignment = Alignment.Center
            ) {
                Icon(summary.action.icon(), contentDescription = null, tint = tone.copy(alpha = contentAlpha), modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    color = scheme.onSurface.copy(alpha = contentAlpha),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = historySubtitle(context, resources, summary, showPlaylistName)
                val syncTag = stringResource(AppR.string.playlist_history_source_sync)
                Text(
                    if (summary.fromSync) {
                        buildAnnotatedString {
                            withStyle(SpanStyle(color = accent.copy(alpha = contentAlpha), fontWeight = FontWeight.SemiBold)) {
                                append(syncTag)
                            }
                            append(" · ")
                            append(subtitle)
                        }
                    } else {
                        AnnotatedString(subtitle)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant.copy(alpha = contentAlpha),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            // 按钮区按内容撑开、文字不换行，英文等较长文案也保持一行
            Box(Modifier.widthIn(min = 72.dp), contentAlignment = Alignment.Center) {
                when {
                    busy -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = accent)
                    reverted -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            stringResource(AppR.string.playlist_history_reverted),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false
                        )
                        if (canRedo) {
                            HapticTextButton(onClick = onRedo, enabled = enabled, contentPadding = HistoryActionPadding) {
                                Text(stringResource(AppR.string.playlist_history_redo), color = accent, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                    else -> HapticTextButton(onClick = onUndo, enabled = enabled, contentPadding = HistoryActionPadding) {
                        Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(AppR.string.playlist_history_undo), color = accent, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
        if (expanded) {
            HistoryDetails(
                summary = summary,
                accent = accent,
                loadEntry = loadEntry,
                currentSongNames = currentSongNames,
                canRollback = !reverted && rollbackSteps > 1 && enabled,
                onRollback = onRollback
            )
        }
    }
}

@Composable
private fun HistoryDetails(
    summary: LocalPlaylistHistorySummary,
    accent: Color,
    loadEntry: suspend () -> LocalPlaylistHistoryEntry?,
    currentSongNames: () -> Map<String, String>,
    canRollback: Boolean,
    onRollback: () -> Unit
) {
    // 排序类记录可能涉及整张大歌单，名字查表和拼接都放到后台，展开时不卡主线程
    val sections by produceState<List<Pair<Int, List<String>>>>(emptyList(), summary.id) {
        val loaded = loadEntry() ?: return@produceState
        value = withContext(Dispatchers.Default) { historyDetailSections(loaded, currentSongNames()) }
    }
    Column(Modifier.padding(start = 50.dp, end = 8.dp, top = 8.dp)) {
        sections.forEach { (titleRes, songs) ->
            Text(
                stringResource(titleRes),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
            )
            songs.take(DETAIL_SONG_LIMIT).forEach { line ->
                Text(line, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (songs.size > DETAIL_SONG_LIMIT) {
                Text(
                    stringResource(AppR.string.playlist_history_songs_more, songs.size - DETAIL_SONG_LIMIT),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (canRollback) {
            HapticTextButton(onClick = onRollback, modifier = Modifier.padding(top = 4.dp)) {
                Icon(Icons.Outlined.History, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(AppR.string.playlist_history_rollback), color = accent)
            }
        }
    }
}

private fun LocalPlaylistHistoryAction.icon(): ImageVector = when (this) {
    LocalPlaylistHistoryAction.CREATE -> Icons.AutoMirrored.Outlined.PlaylistAdd
    LocalPlaylistHistoryAction.DELETE -> Icons.Outlined.DeleteOutline
    LocalPlaylistHistoryAction.RENAME -> Icons.Outlined.DriveFileRenameOutline
    LocalPlaylistHistoryAction.ADD_SONGS -> Icons.Outlined.LibraryAdd
    LocalPlaylistHistoryAction.REMOVE_SONGS -> Icons.Outlined.RemoveCircleOutline
    LocalPlaylistHistoryAction.REORDER -> Icons.Outlined.SwapVert
    LocalPlaylistHistoryAction.INSERT -> Icons.Outlined.MoveDown
    LocalPlaylistHistoryAction.APPLY_SORT -> Icons.AutoMirrored.Outlined.Sort
    LocalPlaylistHistoryAction.SHUFFLE -> Icons.Outlined.Shuffle
    LocalPlaylistHistoryAction.IMPORT_SCAN -> Icons.Outlined.LibraryMusic
    LocalPlaylistHistoryAction.IMPORT_BACKUP -> Icons.Outlined.Restore
    LocalPlaylistHistoryAction.SYNC_SOURCES -> Icons.Outlined.Sync
    LocalPlaylistHistoryAction.EDIT -> Icons.Outlined.Edit
    LocalPlaylistHistoryAction.UNDO -> Icons.AutoMirrored.Outlined.Undo
    LocalPlaylistHistoryAction.ROLLBACK -> Icons.Outlined.History
}

/**
 * 沿着"撤销了谁"往回找到最初的那次操作：
 * 撤销一次是撤销，撤销"撤销"等于重做，以此类推按层数奇偶决定说法
 */
internal fun resolveHistoryUndoChain(
    summary: LocalPlaylistHistorySummary,
    byId: Map<Long, LocalPlaylistHistorySummary>
): Pair<LocalPlaylistHistorySummary, Boolean>? {
    var current = summary
    var depth = 0
    while (current.action == LocalPlaylistHistoryAction.UNDO) {
        val target = current.revertOf.singleOrNull()?.let(byId::get) ?: return null
        current = target
        depth++
        if (depth > MAX_REVERT_CHAIN) return null
    }
    return if (depth == 0) null else current to (depth % 2 == 0)
}

internal fun historyTitle(
    resources: Resources,
    summary: LocalPlaylistHistorySummary,
    byId: Map<Long, LocalPlaylistHistorySummary> = emptyMap()
): String {
    val name = summary.playlistNames.firstOrNull().orEmpty()
    val moved = summary.movedCount
    return when (summary.action) {
        LocalPlaylistHistoryAction.CREATE -> resources.getString(AppR.string.playlist_history_action_create, name)
        LocalPlaylistHistoryAction.DELETE -> resources.getString(AppR.string.playlist_history_action_delete, name)
        LocalPlaylistHistoryAction.RENAME -> resources.getString(
            AppR.string.playlist_history_action_rename,
            summary.renamedFrom.orEmpty(),
            summary.renamedTo.orEmpty()
        )
        LocalPlaylistHistoryAction.ADD_SONGS ->
            resources.getQuantityString(AppR.plurals.playlist_history_action_add, summary.addedCount, summary.addedCount)
        LocalPlaylistHistoryAction.REMOVE_SONGS ->
            resources.getQuantityString(AppR.plurals.playlist_history_action_remove, summary.removedCount, summary.removedCount)
        LocalPlaylistHistoryAction.REORDER ->
            resources.getQuantityString(AppR.plurals.playlist_history_action_reorder, moved, moved)
        LocalPlaylistHistoryAction.INSERT ->
            resources.getQuantityString(AppR.plurals.playlist_history_action_insert, moved, moved)
        LocalPlaylistHistoryAction.APPLY_SORT -> resources.getString(AppR.string.playlist_history_action_apply_sort)
        LocalPlaylistHistoryAction.SHUFFLE -> resources.getString(AppR.string.playlist_history_action_shuffle)
        LocalPlaylistHistoryAction.IMPORT_SCAN ->
            resources.getQuantityString(AppR.plurals.playlist_history_action_import_scan, summary.addedCount, summary.addedCount)
        LocalPlaylistHistoryAction.IMPORT_BACKUP -> resources.getString(AppR.string.playlist_history_action_import_backup)
        LocalPlaylistHistoryAction.SYNC_SOURCES -> resources.getString(
            AppR.string.playlist_history_action_sync_sources,
            summary.addedCount,
            summary.removedCount
        )
        LocalPlaylistHistoryAction.EDIT -> resources.getString(AppR.string.playlist_history_action_edit)
        // 最初的操作还在记录里时直接说明撤销或重做了什么，被淘汰后才用泛称
        LocalPlaylistHistoryAction.UNDO -> resolveHistoryUndoChain(summary, byId)
            ?.let { (origin, redo) ->
                resources.getString(
                    if (redo) AppR.string.playlist_history_action_redo_named else AppR.string.playlist_history_action_undo_named,
                    historyTitle(resources, origin, byId)
                )
            }
            ?: resources.getString(AppR.string.playlist_history_action_undo)
        LocalPlaylistHistoryAction.ROLLBACK -> resources.getQuantityString(
            AppR.plurals.playlist_history_action_rollback,
            summary.revertOf.size,
            summary.revertOf.size
        )
    }
}

private fun historySubtitle(
    context: android.content.Context,
    resources: Resources,
    summary: LocalPlaylistHistorySummary,
    showPlaylistName: Boolean
): String {
    val time = DateUtils.formatDateTime(context, summary.time, DateUtils.FORMAT_SHOW_TIME)
    val playlist = when {
        summary.playlistNames.size > 1 -> resources.getString(
            AppR.string.playlist_history_multi_playlist,
            summary.playlistNames.first(),
            summary.playlistNames.size
        )
        showPlaylistName -> summary.playlistNames.firstOrNull()
        else -> null
    }
    val songTotal = when {
        summary.addedCount + summary.removedCount > 0 -> summary.addedCount + summary.removedCount
        else -> 0
    }
    val songs = summary.sampleSongs.takeIf { it.isNotEmpty() }?.let { sample ->
        val joined = sample.joinToString("、")
        if (songTotal > sample.size) resources.getString(AppR.string.playlist_history_songs_sample, joined, songTotal) else joined
    }
    return listOfNotNull(playlist, time, songs).joinToString(" · ")
}

/** 被撤销、且撤销它的那条没有再被撤销的记录才算"已撤销" */
/** 撤销 [target] 会删除的现存歌单；指定歌单视图时撤销只作用于该歌单 */
internal fun playlistsDeletedByRevert(
    target: LocalPlaylistHistorySummary,
    playlistId: Long?,
    playlists: List<LocalPlaylist>
): List<LocalPlaylist> = target.createdPlaylistIds.orEmpty()
    .filter { playlistId == null || it == playlistId }
    .mapNotNull { id -> playlists.firstOrNull { it.id == id } }

/** 记录相关歌单里每首歌的当前显示名，按身份键一次建表，展开排序记录时逐首查找就不会退化成平方 */
internal fun currentSongNamesByKey(playlists: List<LocalPlaylist>, playlistIds: List<Long>): Map<String, String> {
    val names = HashMap<String, String>()
    playlists.forEach { playlist ->
        if (playlist.id !in playlistIds) return@forEach
        playlist.songs.forEach { song -> names.putIfAbsent(song.stableKey(), song.customName ?: song.name) }
    }
    return names
}

/** 展开后的分段明细：新增、删除、移动；移动的歌只存身份键，用当前歌单里的名字显示 */
internal fun historyDetailSections(
    entry: LocalPlaylistHistoryEntry,
    songNames: Map<String, String>
): List<Pair<Int, List<String>>> {
    val added = entry.changes.flatMap { change -> change.added.map { "${it.name} · ${it.artist}" } }
    val removed = entry.changes.flatMap { change ->
        change.removed.map { "${it.song.customName ?: it.song.name} · ${it.song.customArtist ?: it.song.artist}" } +
            change.deletedPlaylist?.songs.orEmpty().map { "${it.customName ?: it.name} · ${it.customArtist ?: it.artist}" }
    }
    val moved = entry.changes.flatMap { change -> change.moves.mapNotNull { songNames[it.key] } }
    return listOf(
        AppR.string.playlist_history_section_added to added,
        AppR.string.playlist_history_section_removed to removed,
        AppR.string.playlist_history_section_moved to moved
    ).filter { it.second.isNotEmpty() }
}

internal fun effectivelyRevertedIds(
    summaries: List<LocalPlaylistHistorySummary>,
    playlistId: Long? = null
): Set<Long> {
    val byId = summaries.associateBy { it.id }
    val memo = HashMap<Long, Boolean>()
    fun reverted(id: Long, depth: Int): Boolean = memo.getOrPut(id) {
        // 歌单视图里，只在这个歌单被撤销的共享记录也算已撤销
        val by = byId[id]?.revertingEntryFor(playlistId) ?: return@getOrPut false
        // 撤销它的记录已被淘汰时，按已撤销处理
        val revertingEntry = byId[by] ?: return@getOrPut true
        depth > MAX_REVERT_CHAIN || !reverted(revertingEntry.id, depth + 1)
    }
    return summaries.filter { reverted(it.id, 0) }.mapTo(HashSet()) { it.id }
}

private fun groupHistoryByDay(summaries: List<LocalPlaylistHistorySummary>, resources: Resources): List<HistoryListItem> {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val items = ArrayList<HistoryListItem>(summaries.size + 8)
    var currentDay: LocalDate? = null
    summaries.forEach { summary ->
        val day = Instant.ofEpochMilli(summary.time).atZone(zone).toLocalDate()
        if (day != currentDay) {
            currentDay = day
            val label = when (day) {
                today -> resources.getString(AppR.string.playlist_history_today)
                today.minusDays(1) -> resources.getString(AppR.string.playlist_history_yesterday)
                else -> day.toString()
            }
            items += HistoryListItem.Day(label)
        }
        items += HistoryListItem.Entry(summary)
    }
    return items
}

private val HistoryActionPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
private val historyFadeIn = tween<Float>(durationMillis = 200, delayMillis = 60)
private val historyPlacement = spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset.VisibilityThreshold)

private const val MESSAGE_VISIBLE_MS = 2_500L
private const val DETAIL_SONG_LIMIT = 20
private const val MAX_REVERT_CHAIN = 64
