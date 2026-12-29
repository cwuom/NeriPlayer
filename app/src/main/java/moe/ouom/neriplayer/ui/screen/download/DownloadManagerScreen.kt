package moe.ouom.neriplayer.ui.screen.download

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.screen.download/DownloadManagerScreen
 * Updated: 2026/3/23
 */


import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionRemoval
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionTools
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionTrayHost
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.component.common.CleanSearchField
import android.app.Application
import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import moe.ouom.neriplayer.ui.component.control.TextButton
import moe.ouom.neriplayer.ui.component.control.IconButton
import moe.ouom.neriplayer.ui.component.control.OutlinedTextField
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import moe.ouom.neriplayer.ui.component.overlay.DialogActionTextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeleteProgress
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeleteResult
import moe.ouom.neriplayer.ui.component.download.DownloadedSongDeleteProgressCard
import moe.ouom.neriplayer.ui.component.download.isDownloadedSongDeletionRunning
import moe.ouom.neriplayer.ui.navigation.scrollToTopForReselect
import moe.ouom.neriplayer.ui.navigation.scrollToTopOnTitleBarTap
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface
import moe.ouom.neriplayer.ui.viewmodel.DownloadManagerViewModel
import moe.ouom.neriplayer.common.format.formatFileSize
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.navigation.miniplayer.MiniPlayerRevealOnPageChange
import moe.ouom.neriplayer.ui.screen.playlist.areDisplayedSongKeysSelected
import moe.ouom.neriplayer.ui.screen.playlist.selectedInPageOrder
import moe.ouom.neriplayer.ui.screen.playlist.toggleDisplayedSongSelection

internal const val DOWNLOAD_MANAGER_STATS_TAG = "downloadManagerStats"
internal const val DOWNLOAD_MANAGER_LIST_TAG = "downloadManagerList"
internal val DownloadPageContentMaxWidth = 920.dp

/** 比这还矮的窗口里，统计和搜索跟着歌曲一起滚动。固定在上面的话，多选托盘升起后一行歌都露不全 */
private const val SCROLLING_HEADER_WINDOW_DP = 600

/** 下载页面内容在宽窗口中居中并限制宽度，窄窗口仍然铺满 */
internal fun Modifier.downloadPageContentWidth(): Modifier = this
    .fillMaxWidth()
    .wrapContentWidth(Alignment.CenterHorizontally)
    .widthIn(max = DownloadPageContentMaxWidth)
    .fillMaxWidth()

@Composable
fun DownloadManagerScreen(
    onBack: () -> Unit,
    onOpenDownloadProgress: () -> Unit,
    listState: LazyListState,
    offlineMode: Boolean = false
) {
    val context = LocalContext.current
    val viewModel: DownloadManagerViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                val app = context.applicationContext as Application
                DownloadManagerViewModel(app)
            }
        }
    )
    val downloadedSongs by viewModel.downloadedSongs.collectAsStateWithLifecycle()
    val legacyPreviewClips by viewModel.legacyPreviewClips.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val deleteProgress by viewModel.downloadedSongDeleteProgress.collectAsStateWithLifecycle()
    val deleteFailureDismissed by
        viewModel.downloadedSongDeleteFailureDismissed.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        if (viewModel.downloadedSongs.value.isEmpty() && !viewModel.isRefreshing.value) {
            viewModel.refreshDownloadedSongs()
        }
    }

    DownloadManagerContent(
        downloadedSongs = downloadedSongs,
        legacyPreviewClips = legacyPreviewClips,
        isRefreshing = isRefreshing,
        deleteProgress = deleteProgress,
        deleteFailureDismissed = deleteFailureDismissed,
        listState = listState,
        offlineMode = offlineMode,
        onBack = onBack,
        onOpenDownloadProgress = onOpenDownloadProgress,
        onRefresh = { viewModel.refreshDownloadedSongs(forceRefresh = true) },
        onDismissDeleteFailure = viewModel::dismissDownloadedSongDeleteFailure,
        onDeleteSongs = viewModel::deleteDownloadedSongs,
        onPlaySong = viewModel::playDownloadedSong
    )
}

/** 已下载页面的多选与删除确认状态，所有修改都发生在点击回调或删除结果回调中 */
@Stable
internal class DownloadManagerSelectionState {
    var selectionMode by mutableStateOf(false)
        private set
    var selectedSongKeys by mutableStateOf(setOf<String>())
        private set
    var songsPendingDelete by mutableStateOf<List<DownloadedSong>>(emptyList())
        private set
    var songToDelete by mutableStateOf<DownloadedSong?>(null)
        private set
    var showMultiDeleteDialog by mutableStateOf(false)
        private set
    var deletingSongCount by mutableIntStateOf(0)
        private set
    var deleteResult by mutableStateOf<DownloadedSongDeleteResult?>(null)
        private set
    private var fullLibrarySelectionRequested by mutableStateOf(false)
    private var deleteEntireLibraryPending by mutableStateOf(false)

    fun enterSelectionMode() {
        selectionMode = true
    }

    fun exitSelectionMode() {
        songsPendingDelete = emptyList()
        selectionMode = false
        selectedSongKeys = emptySet()
        fullLibrarySelectionRequested = false
    }

    /** 搜索时只勾选看得到的 [displayedSongs]，没有搜索又全都勾上了才算要清空整个下载库 */
    fun toggleSelectAll(displayedSongs: List<DownloadedSong>, downloadedSongs: List<DownloadedSong>) {
        val displayedKeys = displayedSongs.mapTo(linkedSetOf(), DownloadedSong::deletionIdentity)
        selectedSongKeys = toggleDisplayedSongSelection(selectedSongKeys, displayedKeys)
        fullLibrarySelectionRequested =
            displayedSongs.size == downloadedSongs.size && isAllDownloadedSongsSelected(selectedSongKeys, downloadedSongs)
    }

    fun toggleSong(selectionKey: String, selected: Boolean) {
        fullLibrarySelectionRequested = false
        selectedSongKeys = toggleSelectedDownloadSongKeys(
            currentSelection = selectedSongKeys,
            selectionKey = selectionKey,
            selected = selected
        )
    }

    fun startSelectionFrom(song: DownloadedSong) {
        if (selectionMode) return
        selectionMode = true
        fullLibrarySelectionRequested = false
        selectedSongKeys = setOf(song.deletionIdentity())
    }

    fun requestDeleteSelected(downloadedSongs: List<DownloadedSong>) {
        if (selectedSongKeys.isEmpty()) return
        songsPendingDelete = captureSongsPendingDelete(
            downloadedSongs = downloadedSongs,
            selectedSongKeys = selectedSongKeys
        )
        if (songsPendingDelete.isNotEmpty()) {
            deleteEntireLibraryPending = fullLibrarySelectionRequested && isAllDownloadedSongsSelected(selectedSongKeys, downloadedSongs)
            showMultiDeleteDialog = true
        }
    }

    fun dismissMultiDelete() {
        showMultiDeleteDialog = false
        songsPendingDelete = emptyList()
        deleteEntireLibraryPending = false
    }

    fun confirmMultiDelete(delete: (List<DownloadedSong>, Boolean) -> Unit) {
        val songsToDelete = songsPendingDelete
        deletingSongCount = songsToDelete.size
        delete(songsToDelete, deleteEntireLibraryPending)
        songsPendingDelete = emptyList()
        deleteEntireLibraryPending = false
        fullLibrarySelectionRequested = false
        selectedSongKeys = emptySet()
        selectionMode = false
        showMultiDeleteDialog = false
    }

    fun requestDelete(song: DownloadedSong) {
        songToDelete = song
    }

    fun dismissSingleDelete() {
        songToDelete = null
    }

    fun confirmSingleDelete(delete: (DownloadedSong) -> Unit) {
        songToDelete?.let { song ->
            deletingSongCount = 1
            delete(song)
        }
        songToDelete = null
    }

    fun reportDeleteResult(result: DownloadedSongDeleteResult) {
        deletingSongCount = 0
        deleteResult = result
    }

    fun consumeDeleteResult() {
        deleteResult = null
    }

    fun sanitize(downloadedSongs: List<DownloadedSong>) {
        val sanitizedState = sanitizeDownloadSelectionState(
            selectionMode = selectionMode,
            selectedSongKeys = selectedSongKeys,
            downloadedSongs = downloadedSongs
        )
        if (sanitizedState.selectionMode != selectionMode) {
            selectionMode = sanitizedState.selectionMode
        }
        if (sanitizedState.selectedSongKeys != selectedSongKeys) {
            selectedSongKeys = sanitizedState.selectedSongKeys
        }
        // 全选以后又下载好了新歌，那首没有勾上，不能再按清空整个下载库来删
        if (!isAllDownloadedSongsSelected(selectedSongKeys, downloadedSongs)) fullLibrarySelectionRequested = false
        val pending = songsPendingDelete.mapTo(HashSet(), DownloadedSong::deletionIdentity)
        if (downloadedSongs.any { it.deletionIdentity() !in pending }) deleteEntireLibraryPending = false
    }
}

internal fun downloadDeleteResultMessage(
    resources: Resources,
    result: DownloadedSongDeleteResult
): String {
    val deletedCount = result.deletedSongs.size
    val failedCount = result.failedSongs.size
    return when {
        result.physicalCleanupPending -> resources.getQuantityString(
            AppR.plurals.local_files_delete_downloaded_cleanup_pending,
            deletedCount + failedCount,
            deletedCount + failedCount
        )
        deletedCount > 0 && failedCount == 0 -> resources.getQuantityString(
            AppR.plurals.local_files_delete_downloaded_success,
            deletedCount,
            deletedCount
        )
        deletedCount > 0 -> resources.getQuantityString(
            CoreCommonR.plurals.local_files_delete_downloaded_partial,
            deletedCount,
            deletedCount,
            failedCount
        )
        else -> resources.getString(CoreCommonR.string.local_files_delete_downloaded_failed)
    }
}

@Composable
internal fun DownloadManagerContent(
    downloadedSongs: List<DownloadedSong>,
    legacyPreviewClips: Map<String, Long>,
    isRefreshing: Boolean,
    deleteProgress: DownloadedSongDeleteProgress?,
    deleteFailureDismissed: Boolean,
    listState: LazyListState,
    offlineMode: Boolean,
    onBack: () -> Unit,
    onOpenDownloadProgress: () -> Unit,
    onRefresh: () -> Unit,
    onDismissDeleteFailure: (Long) -> Unit,
    onDeleteSongs: (List<DownloadedSong>, Boolean, (DownloadedSongDeleteResult) -> Unit) -> Unit,
    onPlaySong: (DownloadedSong) -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val selection = remember { DownloadManagerSelectionState() }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val displayedSongs = remember(downloadedSongs, searchQuery) { filterDownloadedSongs(downloadedSongs, searchQuery) }
    val playable = remember(downloadedSongs) { PlayableDownloads() }
    val displayedKeys = remember(displayedSongs) { displayedSongs.mapTo(HashSet(), DownloadedSong::deletionIdentity) }
    val deletionInProgress = selection.deletingSongCount > 0 ||
        isDownloadedSongDeletionRunning(deleteProgress)

    val deleteResult = selection.deleteResult
    LaunchedEffect(deleteResult) {
        val result = deleteResult ?: return@LaunchedEffect
        AppFeedback.showToast(
            context = context,
            message = downloadDeleteResultMessage(resources, result)
        )
        selection.consumeDeleteResult()
    }

    SelectionTrayHost(
        selecting = selection.selectionMode,
        songs = {
            selectedInPageOrder(displayedSongs, downloadedSongs, selection.selectedSongKeys, DownloadedSong::deletionIdentity)
                .map(playable::of)
        },
        onDone = selection::exitSelectionMode,
        tools = SelectionTools(
            canDownload = false,
            removal = SelectionRemoval(CoreCommonR.string.download_delete_selected, enabled = !deletionInProgress) {
                selection.requestDeleteSelected(downloadedSongs)
            }
        ),
        modifier = Modifier.fillMaxSize()
    ) {
        Column(Modifier.fillMaxSize()) {
            DownloadManagerTopBar(
                selectionMode = selection.selectionMode,
                selectedCount = selection.selectedSongKeys.size,
                allSelected = areDisplayedSongKeysSelected(selection.selectedSongKeys, displayedKeys),
                deletionInProgress = deletionInProgress,
                onBack = onBack,
                onToggleSelectAll = { selection.toggleSelectAll(displayedSongs, downloadedSongs) },
                onExitSelection = selection::exitSelectionMode,
                onOpenDownloadProgress = onOpenDownloadProgress,
                onRefresh = onRefresh,
                onEnterSelection = selection::enterSelectionMode,
                onTitleBarTap = { listState.scrollToTopForReselect() }
            )

            DownloadedSongDeleteProgressCard(
                progress = deleteProgress,
                failureDismissed = deleteFailureDismissed,
                onDismissFailure = onDismissDeleteFailure,
                requestedSongCount = selection.deletingSongCount,
                modifier = Modifier
                    .downloadPageContentWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            )

            // 下载统计信息
            val totalSize = remember(downloadedSongs) {
                downloadedSongs.sumOf { it.fileSize }
            }
            LaunchedEffect(downloadedSongs, selection.selectionMode) {
                selection.sanitize(downloadedSongs)
            }
            val header: @Composable (Modifier) -> Unit = { width ->
                DownloadManagerStatsCard(songCount = downloadedSongs.size, totalSize = totalSize, modifier = width)
                Spacer(modifier = Modifier.height(16.dp))
                DownloadManagerSearchField(query = searchQuery, onQueryChange = { searchQuery = it }, modifier = width)
                Spacer(modifier = Modifier.height(16.dp))
            }
            val headerScrolls = LocalConfiguration.current.screenHeightDp < SCROLLING_HEADER_WINDOW_DP
            if (!headerScrolls) header(Modifier.downloadPageContentWidth().padding(horizontal = 16.dp))

            // 多选优先退出
            BackHandler(enabled = selection.selectionMode) { selection.exitSelectionMode() }

            DownloadedSongsList(
                songs = displayedSongs,
                legacyPreviewClips = legacyPreviewClips,
                isRefreshing = isRefreshing,
                searchActive = searchQuery.isNotBlank(),
                listState = listState,
                selectionMode = selection.selectionMode,
                selectedSongKeys = selection.selectedSongKeys,
                deletionInProgress = deletionInProgress,
                offlineMode = offlineMode,
                onPlay = onPlaySong,
                onDeleteRequest = selection::requestDelete,
                onSelectionToggle = selection::toggleSong,
                onLongClick = selection::startSelectionFrom,
                header = header.takeIf { headerScrolls }
            )
        }
    }

    selection.songToDelete?.let { song ->
        DownloadSingleDeleteDialog(
            songName = song.name,
            deletionInProgress = deletionInProgress,
            onConfirm = {
                selection.confirmSingleDelete { target ->
                    onDeleteSongs(listOf(target), false, selection::reportDeleteResult)
                }
            },
            onDismiss = selection::dismissSingleDelete
        )
    }

    if (selection.showMultiDeleteDialog) {
        DownloadMultiDeleteDialog(
            songCount = selection.songsPendingDelete.size,
            deletionInProgress = deletionInProgress,
            onConfirm = {
                selection.confirmMultiDelete { songs, deleteEntireLibrary ->
                    onDeleteSongs(songs, deleteEntireLibrary, selection::reportDeleteResult)
                }
            },
            onDismiss = selection::dismissMultiDelete
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DownloadManagerTopBar(
    selectionMode: Boolean,
    selectedCount: Int,
    allSelected: Boolean,
    deletionInProgress: Boolean,
    onBack: () -> Unit,
    onToggleSelectAll: () -> Unit,
    onExitSelection: () -> Unit,
    onOpenDownloadProgress: () -> Unit,
    onRefresh: () -> Unit,
    onEnterSelection: () -> Unit,
    onTitleBarTap: suspend () -> Unit
) {
    val context = LocalContext.current
    TopAppBar(
        title = {
            Column {
                Text(
                    stringResource(CoreCommonR.string.download_manager_title),
                    style = MaterialTheme.typography.titleLarge
                )
                Text(
                    stringResource(CoreCommonR.string.download_manager_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(CoreCommonR.string.action_back))
            }
        },
        modifier = if (selectionMode) Modifier else Modifier.scrollToTopOnTitleBarTap(onTitleBarTap),
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent
        ),
        actions = {
            if (selectionMode) {
                // 多选模式下的操作按钮
                Text(
                    text = pluralStringResource(
                        AppR.plurals.download_selected_count,
                        selectedCount,
                        selectedCount
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(end = 8.dp)
                )
                // 全选/取消全选按钮
                IconButton(
                    enabled = !deletionInProgress,
                    onClick = {
                        context.performHapticFeedback()
                        onToggleSelectAll()
                    }
                ) {
                    Icon(
                        if (allSelected) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                        contentDescription = stringResource(
                            if (allSelected) CoreCommonR.string.action_deselect_all else CoreCommonR.string.action_select_all
                        )
                    )
                }
                IconButton(
                    onClick = {
                        context.performHapticFeedback()
                        onExitSelection()
                    }
                ) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(CoreCommonR.string.download_exit_selection))
                }
            } else {
                // 正常模式下的操作按钮
                IconButton(
                    onClick = {
                        context.performHapticFeedback()
                        onOpenDownloadProgress()
                    }
                ) {
                    Icon(Icons.Default.CloudDownload, contentDescription = stringResource(CoreCommonR.string.download_progress))
                }
                IconButton(
                    onClick = {
                        context.performHapticFeedback()
                        onRefresh()
                    }
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = stringResource(CoreCommonR.string.action_refresh))
                }
                IconButton(
                    onClick = {
                        context.performHapticFeedback()
                        onEnterSelection()
                    }
                ) {
                    Icon(Icons.Default.CheckBoxOutlineBlank, contentDescription = stringResource(CoreCommonR.string.action_multi_select))
                }
            }
        }
    )
}

@Composable
private fun DownloadManagerStatsCard(songCount: Int, totalSize: Long, modifier: Modifier) {
    Box(modifier = modifier.testTag(DOWNLOAD_MANAGER_STATS_TAG)) {
        val shape = neriRoundedShape(16.dp)
        val baseColor = MaterialTheme.colorScheme.surfaceVariant
        AdvancedGlassSurface(
            role = AdvancedGlassRole.SemanticCard,
            modifier = Modifier.fillMaxWidth(),
            shape = shape,
            fallbackColor = baseColor.copy(alpha = 0.3f),
            tintColor = baseColor
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically
            ) {
                DownloadManagerStat(
                    value = songCount.toString(),
                    label = stringResource(CoreCommonR.string.downloaded_songs)
                )

                VerticalDivider(
                    modifier = Modifier
                        .height(32.dp)
                        .width(1.dp),
                    color = if (NeriDesign.isClean) {
                        MaterialTheme.colorScheme.outlineVariant
                    } else {
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                    }
                )

                DownloadManagerStat(
                    value = formatFileSize(totalSize),
                    label = stringResource(CoreCommonR.string.download_space_used)
                )
            }
        }
    }
}

@Composable
private fun DownloadManagerStat(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun DownloadManagerSearchField(query: String, onQueryChange: (String) -> Unit, modifier: Modifier) {
    if (NeriDesign.isClean) {
        CleanSearchField(
            query = query,
            onQueryChange = onQueryChange,
            placeholder = stringResource(CoreCommonR.string.download_search_hint),
            modifier = modifier
        )
        return
    }
    MiniPlayerRevealOnPageChange { query }
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier,
        placeholder = { Text(stringResource(CoreCommonR.string.download_search_hint)) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = stringResource(CoreCommonR.string.action_search)) },
        singleLine = true,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = MaterialTheme.colorScheme.outline
        )
    )
}

@Composable
private fun DownloadSingleDeleteDialog(
    songName: String,
    deletionInProgress: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(AppR.string.dialog_confirm_delete)) },
        text = { DialogMessage(stringResource(CoreCommonR.string.download_delete_confirm, songName)) },
        confirmButton = {
            DialogActionTextButton(enabled = !deletionInProgress, onClick = onConfirm) {
                Text(stringResource(CoreCommonR.string.action_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(CoreCommonR.string.action_cancel))
            }
        }
    )
}

@Composable
private fun DownloadMultiDeleteDialog(
    songCount: Int,
    deletionInProgress: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(AppR.string.dialog_confirm_delete)) },
        text = {
            DialogMessage(
                pluralStringResource(
                    AppR.plurals.download_delete_selected_confirm,
                    songCount,
                    songCount
                )
            )
        },
        confirmButton = {
            DialogActionTextButton(enabled = !deletionInProgress, onClick = onConfirm) {
                Text(stringResource(CoreCommonR.string.action_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(CoreCommonR.string.action_cancel))
            }
        }
    )
}

internal fun toggleSelectedDownloadSongKeys(
    currentSelection: Set<String>,
    selectionKey: String,
    selected: Boolean
): Set<String> {
    return if (selected) {
        currentSelection + selectionKey
    } else {
        currentSelection - selectionKey
    }
}

internal fun captureSongsPendingDelete(
    downloadedSongs: List<DownloadedSong>,
    selectedSongKeys: Set<String>
): List<DownloadedSong> {
    if (selectedSongKeys.isEmpty()) {
        return emptyList()
    }
    return downloadedSongs
        .filter { song -> selectedSongKeys.contains(song.deletionIdentity()) }
        .distinctBy(DownloadedSong::deletionIdentity)
}

internal fun isAllDownloadedSongsSelected(
    selectedSongKeys: Set<String>,
    downloadedSongs: List<DownloadedSong>
): Boolean {
    val availableSongKeys = downloadedSongs
        .mapTo(linkedSetOf(), DownloadedSong::deletionIdentity)
    return availableSongKeys.isNotEmpty() && selectedSongKeys == availableSongKeys
}

internal data class DownloadSelectionState(
    val selectionMode: Boolean,
    val selectedSongKeys: Set<String>
)

internal fun sanitizeDownloadSelectionState(
    selectionMode: Boolean,
    selectedSongKeys: Set<String>,
    downloadedSongs: List<DownloadedSong>
): DownloadSelectionState {
    if (!selectionMode) {
        return DownloadSelectionState(
            selectionMode = false,
            selectedSongKeys = emptySet()
        )
    }
    val validKeys = downloadedSongs.mapTo(mutableSetOf(), DownloadedSong::deletionIdentity)
    if (validKeys.isEmpty()) {
        return DownloadSelectionState(
            selectionMode = false,
            selectedSongKeys = emptySet()
        )
    }
    return DownloadSelectionState(
        selectionMode = true,
        selectedSongKeys = selectedSongKeys.intersect(validKeys)
    )
}
