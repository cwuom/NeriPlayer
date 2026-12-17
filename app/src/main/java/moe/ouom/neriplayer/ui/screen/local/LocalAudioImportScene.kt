package moe.ouom.neriplayer.ui.screen.local

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.identity.isSyncableRemoteSong
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.ui.component.local.LocalSongSyncConfirmDialog
import moe.ouom.neriplayer.ui.component.playlist.PlaylistExportSheet
import moe.ouom.neriplayer.ui.component.playlist.showLocalAudioImportResult
import moe.ouom.neriplayer.ui.component.playlist.showLocalAudioPlaylistAddResult
import moe.ouom.neriplayer.ui.screen.playback.shouldConfirmFavoriteSync
import moe.ouom.neriplayer.ui.screen.playlist.LocalScanPreviewScreen
import moe.ouom.neriplayer.ui.viewmodel.playlist.LocalAudioImportViewModel
import moe.ouom.neriplayer.ui.viewmodel.playlist.LocalScanPreviewState

/** 扫描结果页：勾选要导入的歌曲，导入本地库或者直接加进歌单 */
@Composable
internal fun LocalAudioImportScene(
    onClose: () -> Unit,
    viewModel: LocalAudioImportViewModel = viewModel()
) {
    val context = LocalContext.current
    val state by viewModel.previewState.collectAsStateWithLifecycle()
    // 扫描没完成会自己收起；进程被回收后只剩导航记录，也没有结果可以显示
    LaunchedEffect(state.visible) { if (!state.visible) onClose() }
    // 退场动画期间继续画最后一次的结果，不闪成空列表
    var shown by remember { mutableStateOf(LocalScanPreviewState()) }
    if (state.visible) shown = state
    var choosingPlaylist by remember { mutableStateOf(false) }

    LocalScanPreviewScreen(
        isScanning = shown.isScanning,
        scanProgress = shown.scanProgress,
        songs = shown.songs,
        query = shown.query,
        onQueryChange = viewModel::updateQuery,
        metadataOnly = shown.metadataOnly,
        onMetadataOnlyChange = viewModel::updateMetadataOnly,
        hideExistingLocalPlaylistSongs = shown.hideExistingLocalPlaylistSongs,
        onHideExistingLocalPlaylistSongsChange = viewModel::updateHideExistingSongs,
        existingLocalPlaylistKeys = shown.existingLocalPlaylistKeys,
        hideDuplicateMetadataSongs = shown.hideDuplicateMetadataSongs,
        onHideDuplicateMetadataSongsChange = viewModel::updateHideDuplicateSongs,
        duplicateMetadataKeys = shown.duplicateMetadataKeys,
        metadataPendingKeys = shown.metadataPendingKeys,
        selectedKeys = shown.selectedKeys,
        onSelectedKeysChange = viewModel::updateSelection,
        snackbarHostState = remember { SnackbarHostState() },
        onBack = viewModel::clearPreview,
        onImport = {
            val repository = LocalPlaylistRepository.getInstance(context)
            viewModel.importSongs(shown.selectedSongs()) { showLocalAudioImportResult(context, repository, it) }
            viewModel.clearPreview()
        },
        onSecondaryAction = { choosingPlaylist = true },
        secondaryActionLabel = stringResource(CoreCommonR.string.download_scan_add_to_playlist)
    )
    if (choosingPlaylist) {
        ScannedSongsPlaylistPicker(shown.selectedSongs(), viewModel, onDismiss = { choosingPlaylist = false })
    }
}

@Composable
private fun ScannedSongsPlaylistPicker(
    songs: List<SongItem>,
    viewModel: LocalAudioImportViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val repository = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val playlists by repository.playlists.collectAsStateWithLifecycle()
    var sheetOpen by remember { mutableStateOf(true) }
    var pendingAdd by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun add(target: LocalPlaylist?, action: () -> Unit) {
        if (needsSyncWarning(context, songs, target)) pendingAdd = action else action()
    }

    fun createAndAdd(name: String) = viewModel.createPlaylist(name, songs) {
        showLocalAudioPlaylistAddResult(context, repository, it, target = null)
    }

    fun addTo(target: LocalPlaylist) = viewModel.addToPlaylist(target.id, songs) {
        showLocalAudioPlaylistAddResult(context, repository, it, target)
    }

    // 选完歌单后列表会自己收起；只能留在本机的歌曲还要再确认一次，确认框出来后才算结束
    if (sheetOpen) {
        PlaylistExportSheet(
            title = stringResource(CoreCommonR.string.download_scan_add_to_playlist),
            playlists = playlists.filterNot { LocalFilesPlaylist.isSystemPlaylist(it, context) },
            selectedCount = songs.size,
            onDismissRequest = {
                sheetOpen = false
                if (pendingAdd == null) onDismiss()
            },
            onCreateAndExport = { name -> add(target = null) { createAndAdd(name) } },
            onExportToPlaylist = { target -> add(target) { addTo(target) } },
            createActionLabel = stringResource(CoreCommonR.string.playlist_create_and_add)
        )
    }
    pendingAdd?.let { confirmedAdd ->
        LocalSongSyncConfirmDialog(
            actionLabel = stringResource(CoreCommonR.string.playlist_add_to),
            onConfirm = {
                confirmedAdd()
                onDismiss()
            },
            onDismiss = onDismiss
        )
    }
}

/** 纯本地文件加进歌单后不会同步到其他设备；我喜欢的音乐有自己的判断 */
private fun needsSyncWarning(context: Context, songs: List<SongItem>, target: LocalPlaylist?): Boolean {
    if (target != null && FavoritesPlaylist.isSystemPlaylist(target, context) && !shouldConfirmFavoriteSync(songs, context)) {
        return false
    }
    return songs.any { !it.isSyncableRemoteSong(context) }
}

private fun LocalScanPreviewState.selectedSongs(): List<SongItem> = songs.filter { it.stableKey() in selectedKeys }
