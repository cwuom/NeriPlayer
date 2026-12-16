package moe.ouom.neriplayer.ui.viewmodel.playlist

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
 * File: moe.ouom.neriplayer.ui.viewmodel.playlist/LocalPlaylistDetailViewModel
 * Updated: 2026/3/23
 */

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.identity.stableKey
import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.local.audioimport.LocalAudioImportManager
import moe.ouom.neriplayer.data.model.local.LocalAudioImportResult
import moe.ouom.neriplayer.data.model.local.LocalAudioScanPhase
import moe.ouom.neriplayer.data.model.local.LocalAudioScanProgress
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistDeleteResult
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongDeleteResult
import moe.ouom.neriplayer.data.local.playlist.runLocalPlaylistMutationSafely
import moe.ouom.neriplayer.data.local.refresh.LocalLibraryAutoRefresh
import moe.ouom.neriplayer.data.model.netease.playlist.NeteaseLikeSyncResult
import moe.ouom.neriplayer.data.model.netease.playlist.NeteaseRemotePlaylist
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.common.logging.NPLogger

data class LocalPlaylistDetailUiState(
    val playlist: LocalPlaylist? = null,
    val isResolved: Boolean = false,
    val initializationFailed: Boolean = false,
    val requestedPlaylistId: Long? = null
)

data class LocalAudioImportUiResult(
    val importedCount: Int,
    val failedCount: Int,
    val addedSongs: List<SongItem> = emptyList(),
    val createdPlaylist: LocalPlaylist? = null
)

data class LocalFilesDownloadedSongDeleteUiResult(
    val deletedCount: Int,
    val notDeletedCount: Int,
    val physicalCleanupPending: Boolean = false
)

internal fun shouldScheduleLocalDurationRefresh(song: SongItem): Boolean {
    if (song.durationMs > 0L) return false
    if (!song.localFilePath.isNullOrBlank()) return true
    val reference = song.mediaUri ?: return false
    return isLocalPlaybackReference(reference)
}

private fun isLocalPlaybackReference(reference: String): Boolean {
    return reference.startsWith("content://", ignoreCase = true) ||
        reference.startsWith("file://", ignoreCase = true) ||
        reference.startsWith("/")
}

/** 最近一次完成的扫描；[folderUri] 为空表示全盘扫描 */
private class CompletedLibraryScan(val folderUri: Uri?, val songs: List<SongItem>)

data class LocalMetadataProcessingState(
    val isProcessing: Boolean = false,
    val playlistId: Long? = null,
    val processedCount: Int = 0,
    val totalCount: Int = 0
)

@Suppress("unused")
class LocalPlaylistDetailViewModel @JvmOverloads constructor(
    application: Application,
    private val libraryRefresh: () -> LocalLibraryAutoRefresh? = {
        if (AppContainer.isInitialized()) AppContainer.localLibraryAutoRefresh else null
    },
    playlistRepository: () -> LocalPlaylistRepository = { LocalPlaylistRepository.getInstance(application) }
) : AndroidViewModel(application) {
    private companion object {
        const val TAG = "LocalPlaylistScanVM"
        const val SCAN_PREVIEW_HYDRATION_BATCH_SIZE = 32
        const val SCAN_PREVIEW_HYDRATION_PARALLELISM = 8
    }

    private val app = application
    private val repo = playlistRepository()

    private val _uiState = MutableStateFlow(LocalPlaylistDetailUiState())
    val uiState: StateFlow<LocalPlaylistDetailUiState> = _uiState

    private val _scanPreviewState = MutableStateFlow(LocalScanPreviewState())
    val scanPreviewState: StateFlow<LocalScanPreviewState> = _scanPreviewState

    private val _metadataProcessingState = MutableStateFlow(LocalMetadataProcessingState())
    val metadataProcessingState: StateFlow<LocalMetadataProcessingState> = _metadataProcessingState

    val downloadedSongDeleteProgress = GlobalDownloadManager.downloadedSongDeleteProgress
    val downloadedSongDeleteFailureDismissed =
        GlobalDownloadManager.downloadedSongDeleteFailureDismissed

    fun dismissDownloadedSongDeleteFailure(deleteId: Long) {
        GlobalDownloadManager.dismissDownloadedSongDeleteFailure(
            getApplication(), deleteId
        )
    }

    private var playlistId: Long = 0L
    private var playlistCollectJob: Job? = null
    private var scanJob: Job? = null
    private var scanPreviewHydrationJob: Job? = null
    private var localDurationRefreshJob: Job? = null
    private var scanSessionId: Long = 0L
    private var completedScan: CompletedLibraryScan? = null

    fun start(id: Long) {
        // 再次进入同一歌单会复用这个 ViewModel 并提前返回，刷新请求要放在前面
        if (id == LocalFilesPlaylist.SYSTEM_ID) libraryRefresh()?.requestRefresh()
        if (playlistId == id && _uiState.value.playlist?.id == id) return
        playlistId = id
        playlistCollectJob?.cancel()
        localDurationRefreshJob?.cancel()
        localDurationRefreshJob = null
        _metadataProcessingState.value = LocalMetadataProcessingState()
        _uiState.value = LocalPlaylistDetailUiState(requestedPlaylistId = id)
        playlistCollectJob = viewModelScope.launch {
            launch {
                val preview = runCatching { repo.readFastPlaylist(id) }
                    .onFailure { error ->
                        NPLogger.w(TAG, "读取本地歌单首屏快照失败: playlistId=$id", error)
                    }
                    .getOrNull()
                    ?: return@launch
                if (playlistId != id || _uiState.value.isResolved || _uiState.value.playlist != null) return@launch
                _uiState.value = _uiState.value.copy(
                    playlist = preview,
                    requestedPlaylistId = id
                )
            }
            if (!repo.awaitInitialized()) {
                if (playlistId != id) return@launch
                NPLogger.e(TAG, "本地歌单仓库初始化失败，无法打开歌单: playlistId=$id")
                _uiState.value = _uiState.value.copy(
                    initializationFailed = true,
                    requestedPlaylistId = id
                )
                return@launch
            }
            var initialLocalDurationRefreshScheduled = false
            repo.playlists.collect { list ->
                val resolvedPlaylist = list.firstOrNull { it.id == id }
                if (
                    !initialLocalDurationRefreshScheduled &&
                    resolvedPlaylist != null &&
                    LocalFilesPlaylist.isSystemPlaylist(resolvedPlaylist, app)
                ) {
                    initialLocalDurationRefreshScheduled = true
                    scheduleMissingLocalDurationRefresh(resolvedPlaylist.songs)
                }
                _uiState.value = LocalPlaylistDetailUiState(
                    playlist = resolvedPlaylist,
                    isResolved = true,
                    requestedPlaylistId = id
                )
            }
        }
    }

    fun rename(newName: String) {
        launchPlaylistMutation("renamePlaylist") {
            repo.renamePlaylist(playlistId, newName)
        }
    }

    fun scanDeviceSongs(onResult: (LocalAudioImportResult) -> Unit) {
        startLocalAudioScan(folderUri = null, onResult) { onProgress ->
            LocalAudioImportManager.scanDeviceSongs(app, onProgress)
        }
    }

    fun scanFolderSongs(folderUri: Uri, onResult: (LocalAudioImportResult) -> Unit) {
        startLocalAudioScan(folderUri, onResult) { onProgress ->
            LocalAudioImportManager.scanFolderSongs(app, folderUri, onProgress)
        }
    }

    private fun startLocalAudioScan(
        folderUri: Uri?,
        onResult: (LocalAudioImportResult) -> Unit,
        scanAction: suspend ((LocalAudioScanProgress) -> Unit) -> LocalAudioImportResult
    ) {
        if (_scanPreviewState.value.isScanning) {
            _scanPreviewState.value = _scanPreviewState.value.copy(visible = true)
            return
        }

        scanJob?.cancel()
        scanPreviewHydrationJob?.cancel()
        val sessionId = ++scanSessionId
        val scanStartedAt = SystemClock.elapsedRealtime()
        _scanPreviewState.value = LocalScanPreviewState(
            visible = true,
            isScanning = true,
            scanProgress = LocalAudioScanProgress()
        )
        NPLogger.d(TAG, "start scan session=$sessionId")

        lateinit var currentJob: Job
        currentJob = viewModelScope.launch {
            try {
                val result = scanAction { progress ->
                    if (scanSessionId == sessionId) {
                        _scanPreviewState.value = _scanPreviewState.value.copy(
                            visible = true,
                            isScanning = true,
                            scanProgress = progress
                        )
                    }
                }
                if (!isActiveScanSession(sessionId, currentJob)) return@launch
                val scanElapsedMs = SystemClock.elapsedRealtime() - scanStartedAt
                NPLogger.d(
                    TAG,
                    "scan action finished: session=$sessionId, songs=${result.songs.size}, failed=${result.failedCount}, completed=${result.completed}, elapsed=${scanElapsedMs}ms"
                )
                val finalizedResult = if (result.completed) {
                    completedScan = CompletedLibraryScan(folderUri, result.songs)
                    libraryRefresh()?.onScanCompleted(folderUri, result.songs)
                    val scanOptions = _scanPreviewState.value
                    val localPlaylists = repo.playlists.value.toList()
                    val completedProgress = LocalAudioScanProgress(
                        scanId = _scanPreviewState.value.scanProgress.scanId,
                        phase = LocalAudioScanPhase.COMPLETED,
                        processed = result.songs.size,
                        total = result.songs.size,
                        discoveredSongs = result.songs.size,
                        elapsedMs = SystemClock.elapsedRealtime() - scanStartedAt
                    )
                    val metadataPendingKeys = if (result.metadataDeferred) {
                        result.songs.mapTo(LinkedHashSet()) { it.stableKey() }
                    } else {
                        emptySet()
                    }
                    val preparedState = withContext(Dispatchers.Default) {
                        buildLocalScanPreviewState(
                            songs = result.songs,
                            localPlaylists = localPlaylists,
                            options = scanOptions,
                            metadataPendingKeys = metadataPendingKeys,
                            selectedKeys = null,
                            progress = completedProgress,
                            hasMeaningfulMetadata = ::hasMeaningfulScanMetadata
                        )
                    }
                    // 歌词、翻译和罗马字在播放或编辑时按需读取, 不阻塞扫描结果
                    _scanPreviewState.value = preparedState.copy(
                        isScanning = false,
                        scanProgress = completedProgress
                    )
                    if (result.metadataDeferred) {
                        scheduleScanPreviewMetadataHydration(
                            sessionId = sessionId,
                            songs = preparedState.songs
                        )
                    }
                    result.copy(
                        songs = preparedState.songs
                    )
                } else {
                    LocalScanPreviewState()
                    result
                }
                onResult(finalizedResult)
            } catch (_: CancellationException) {
                // 用户主动返回时直接取消，不再回调已经离开的界面
                NPLogger.d(TAG, "scan cancelled: session=$sessionId")
            } finally {
                if (scanJob === currentJob) {
                    scanJob = null
                }
                if (scanSessionId == sessionId && _scanPreviewState.value.isScanning) {
                    _scanPreviewState.value = _scanPreviewState.value.copy(isScanning = false)
                }
                NPLogger.d(
                    TAG,
                    "scan session finished: session=$sessionId, totalElapsed=${SystemClock.elapsedRealtime() - scanStartedAt}ms"
                )
            }
        }
        scanJob = currentJob
    }

    fun cancelDeviceSongScan() {
        scanSessionId += 1
        scanJob?.cancel()
        scanPreviewHydrationJob?.cancel()
        scanJob = null
        scanPreviewHydrationJob = null
        if (_scanPreviewState.value.isScanning) {
            _scanPreviewState.value = _scanPreviewState.value.copy(isScanning = false)
        }
    }

    fun updateScanPreviewQuery(query: String) {
        _scanPreviewState.value = _scanPreviewState.value.copy(query = query)
    }

    fun updateScanPreviewSelection(selectedKeys: Set<String>) {
        _scanPreviewState.value = _scanPreviewState.value.copy(selectedKeys = selectedKeys)
    }

    fun updateScanPreviewMetadataOnly(metadataOnly: Boolean) {
        val current = _scanPreviewState.value
        if (current.metadataOnly == metadataOnly) return
        val selectedKeys = if (metadataOnly) {
            val metadataKeys = current.songs
                .asSequence()
                .filter { song ->
                    song.stableKey() in current.metadataPendingKeys ||
                        hasMeaningfulScanMetadata(song)
                }
                .mapTo(LinkedHashSet()) { it.stableKey() }
            current.selectedKeys.intersect(metadataKeys)
        } else {
            current.selectedKeys
        }
        _scanPreviewState.value = current.copy(
            metadataOnly = metadataOnly,
            selectedKeys = selectedKeys
        )
    }

    fun updateScanPreviewHideExistingLocalPlaylistSongs(
        hideExistingLocalPlaylistSongs: Boolean
    ) {
        val current = _scanPreviewState.value
        if (current.hideExistingLocalPlaylistSongs == hideExistingLocalPlaylistSongs) return
        _scanPreviewState.value = current.copy(
            hideExistingLocalPlaylistSongs = hideExistingLocalPlaylistSongs,
            selectedKeys = if (hideExistingLocalPlaylistSongs) {
                current.selectedKeys - current.existingLocalPlaylistKeys
            } else {
                current.selectedKeys
            }
        )
    }

    fun updateScanPreviewHideDuplicateMetadataSongs(hideDuplicateMetadataSongs: Boolean) {
        val current = _scanPreviewState.value
        if (current.hideDuplicateMetadataSongs == hideDuplicateMetadataSongs) return
        _scanPreviewState.value = current.copy(
            hideDuplicateMetadataSongs = hideDuplicateMetadataSongs,
            selectedKeys = if (hideDuplicateMetadataSongs) {
                current.selectedKeys - current.duplicateMetadataKeys
            } else {
                current.selectedKeys
            }
        )
    }

    fun clearScanPreview(cancelScan: Boolean) {
        if (cancelScan) {
            cancelDeviceSongScan()
        } else {
            scanPreviewHydrationJob?.cancel()
            scanPreviewHydrationJob = null
        }
        completedScan = null
        _scanPreviewState.value = LocalScanPreviewState()
    }

    private fun scheduleScanPreviewMetadataHydration(
        sessionId: Long,
        songs: List<SongItem>
    ) {
        scanPreviewHydrationJob?.cancel()
        val candidates = songs.filter(::shouldHydrateScanPreviewMetadata)
        if (candidates.isEmpty()) return

        val hydrationDispatcher = Dispatchers.IO.limitedParallelism(
            SCAN_PREVIEW_HYDRATION_PARALLELISM
        )
        val failureCount = AtomicInteger()
        val firstFailure = AtomicReference<Exception?>()
        scanPreviewHydrationJob = viewModelScope.launch {
            try {
                val batches = candidates.chunked(SCAN_PREVIEW_HYDRATION_BATCH_SIZE)
                batches.forEach { batch ->
                    val hydrated = coroutineScope {
                        batch.map { song ->
                            async(hydrationDispatcher) {
                                try {
                                    LocalAudioImportManager.hydrateLocalSongIdentityMetadata(
                                        context = app,
                                        song = song
                                    )
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (error: Exception) {
                                    failureCount.incrementAndGet()
                                    firstFailure.compareAndSet(null, error)
                                    null
                                }
                            }
                        }.awaitAll()
                    }
                    if (
                        !isActive ||
                        scanSessionId != sessionId ||
                        !_scanPreviewState.value.visible
                    ) {
                        return@launch
                    }
                    _scanPreviewState.value = applyHydratedSongsToScanPreview(
                        state = _scanPreviewState.value,
                        hydratedSongs = hydrated,
                        progress = _scanPreviewState.value.scanProgress,
                        targetKeys = batch.map(SongItem::stableKey),
                        hasMeaningfulMetadata = ::hasMeaningfulScanMetadata
                    )
                }
            } finally {
                if (scanPreviewHydrationJob === coroutineContext[Job]) {
                    scanPreviewHydrationJob = null
                }
                // 扫描可能有上万首，逐首记会淹没日志，只留数量和第一个原因
                firstFailure.get()?.let { error ->
                    NPLogger.w(TAG, "扫描预览补全本地歌曲失败: session=$sessionId, failed=${failureCount.get()}/${candidates.size}", error)
                }
            }
        }
    }

    fun applyScannedSongs(
        songs: List<SongItem>,
        onResult: (LocalAudioImportUiResult) -> Unit
    ) {
        // 界面随后就会清空扫描预览，先取出这次扫描列出的全部文件
        val scan = completedScan
        viewModelScope.launch {
            runLocalPlaylistMutationSafely("applyScannedSongs") {
                val import = suspend { repo.addScannedSongsToLocalFilesPlaylistWithResult(songs) }
                scan?.let { libraryRefresh()?.importScan(it.folderUri, it.songs, songs, import) } ?: import()
            }.onSuccess { addResult ->
                onResult(
                    LocalAudioImportUiResult(
                        importedCount = addResult.addedCount,
                        failedCount = 0,
                        addedSongs = addResult.addedSongs
                    )
                )
            }.onFailure {
                onResult(LocalAudioImportUiResult(importedCount = 0, failedCount = songs.size))
            }
        }
    }

    fun createPlaylistWithScannedSongs(
        name: String,
        songs: List<SongItem>,
        onResult: (LocalAudioImportUiResult) -> Unit
    ) {
        viewModelScope.launch {
            runLocalPlaylistMutationSafely("createPlaylistWithScannedSongs") {
                repo.createPlaylistWithScannedSongs(name, songs)
            }.onSuccess { playlist ->
                onResult(
                    LocalAudioImportUiResult(
                        importedCount = playlist.songs.size,
                        failedCount = 0,
                        addedSongs = playlist.songs.toList(),
                        createdPlaylist = playlist
                    )
                )
            }.onFailure {
                onResult(LocalAudioImportUiResult(importedCount = 0, failedCount = songs.size))
            }
        }
    }

    fun addScannedSongsToPlaylist(
        targetPlaylistId: Long,
        songs: List<SongItem>,
        onResult: (LocalAudioImportUiResult) -> Unit
    ) {
        viewModelScope.launch {
            runLocalPlaylistMutationSafely("addScannedSongsToPlaylist") {
                repo.addScannedSongsToPlaylistWithResult(targetPlaylistId, songs)
            }.onSuccess { addResult ->
                onResult(
                    LocalAudioImportUiResult(
                        importedCount = addResult.addedCount,
                        failedCount = 0,
                        addedSongs = addResult.addedSongs
                    )
                )
            }.onFailure {
                onResult(LocalAudioImportUiResult(importedCount = 0, failedCount = songs.size))
            }
        }
    }

    private fun scheduleMissingLocalDurationRefresh(songs: List<SongItem>) {
        val candidates = songs
            .distinctBy(SongItem::stableKey)
            .filter(::shouldScheduleLocalDurationRefresh)
        if (candidates.isEmpty()) return
        localDurationRefreshJob?.cancel()
        localDurationRefreshJob = viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                repo.refreshMissingLocalSongDurations(candidates)
            }.onFailure { error ->
                if (error !is CancellationException) {
                    NPLogger.w(TAG, "后台补全本地歌曲时长失败: songs=${candidates.size}", error)
                }
            }
        }
    }

    fun removeSongs(
        songs: List<SongItem>,
        onResult: (Result<List<LocalPlaylistSongDeleteResult>>) -> Unit = {}
    ) {
        if (songs.isEmpty()) {
            onResult(Result.success(emptyList()))
            return
        }
        viewModelScope.launch {
            onResult(
                runLocalPlaylistMutationSafely("removeSongs") {
                    repo.removeSongsFromPlaylistByIdentityWithResult(playlistId, songs)
                }
            )
        }
    }

    fun deleteDownloadedSongs(
        songs: List<DownloadedSong>,
        onResult: (LocalFilesDownloadedSongDeleteUiResult) -> Unit
    ) {
        if (songs.isEmpty()) {
            onResult(LocalFilesDownloadedSongDeleteUiResult(0, 0))
            return
        }
        viewModelScope.launch {
            withContext(NonCancellable) {
                val deletion = GlobalDownloadManager.deleteDownloadedSongsWithResult(
                    context = app,
                    songs = songs
                )
                onResult(
                    LocalFilesDownloadedSongDeleteUiResult(
                        deletedCount = deletion.deletedSongs.size,
                        notDeletedCount = deletion.failedSongs.size,
                        physicalCleanupPending = deletion.physicalCleanupPending
                    )
                )
            }
        }
    }

    fun clearSongs(
        onResult: (Result<List<LocalPlaylistSongDeleteResult>>) -> Unit = {}
    ) {
        viewModelScope.launch {
            onResult(
                runLocalPlaylistMutationSafely("clearSongs") {
                    repo.clearPlaylistSongsWithResult(playlistId)
                }
            )
        }
    }

    fun delete(onResult: (Result<List<LocalPlaylistDeleteResult>>) -> Unit) {
        viewModelScope.launch {
            onResult(
                runLocalPlaylistMutationSafely("deletePlaylist") {
                    repo.deletePlaylistsWithResult(listOf(playlistId))
                }
            )
        }
    }

    fun moveSong(from: Int, to: Int) {
        launchPlaylistMutation("moveSong") { repo.moveSong(playlistId, from, to) }
    }

    fun reorderSongs(newOrder: List<SongIdentity>) {
        launchPlaylistMutation("reorderSongs") { repo.reorderSongs(playlistId, newOrder) }
    }

    fun removeSong(songId: Long) {
        launchPlaylistMutation("removeSong") { repo.removeSongFromPlaylist(playlistId, songId) }
    }

    fun syncFavoritesToNeteaseLiked(onResult: (NeteaseLikeSyncResult) -> Unit) {
        viewModelScope.launch {
            val result = repo.syncFavoritesToNeteaseLiked(AppContainer.neteaseClient)
            logNeteaseSync("favorites -> liked", result)
            onResult(result)
        }
    }

    fun syncSongsToNeteaseLiked(
        songs: List<SongItem>,
        onResult: (NeteaseLikeSyncResult) -> Unit
    ) {
        viewModelScope.launch {
            val result = repo.syncSongsToNeteaseLiked(AppContainer.neteaseClient, songs)
            logNeteaseSync("songs -> liked", result)
            onResult(result)
        }
    }

    fun fetchNeteaseRemotePlaylists(
        onResult: (Result<List<NeteaseRemotePlaylist>>) -> Unit
    ): Job {
        return viewModelScope.launch {
            onResult(
                runCatching {
                    repo.fetchNeteaseRemotePlaylists(AppContainer.neteaseClient)
                }.logFailure(TAG) { "读取网易云歌单列表失败" }
            )
        }
    }

    fun syncSongsToNeteasePlaylist(
        targetPlaylistId: Long,
        songs: List<SongItem>,
        onResult: (NeteaseLikeSyncResult) -> Unit
    ) {
        viewModelScope.launch {
            val result = repo.syncSongsToNeteasePlaylist(
                client = AppContainer.neteaseClient,
                targetPlaylistId = targetPlaylistId,
                songs = songs
            )
            logNeteaseSync("songs -> playlist $targetPlaylistId", result)
            onResult(result)
        }
    }

    private fun logNeteaseSync(operation: String, result: NeteaseLikeSyncResult) {
        val summary = "网易云同步 $operation: total=${result.totalSongs}, added=${result.added}, existing=${result.skippedExisting}, " +
            "unsupported=${result.skippedUnsupported}, failed=${result.failed}, message=${result.message}"
        if (result.failed > 0) NPLogger.w(TAG, summary) else NPLogger.i(TAG, summary)
    }

    private fun isActiveScanSession(sessionId: Long, currentJob: Job): Boolean {
        return scanJob === currentJob && scanSessionId == sessionId
    }

    private fun launchPlaylistMutation(
        operation: String,
        mutation: suspend () -> Unit
    ) {
        viewModelScope.launch {
            runLocalPlaylistMutationSafely(operation, mutation)
        }
    }

    private fun hasMeaningfulScanMetadata(song: SongItem): Boolean {
        return hasMeaningfulLocalScanMetadata(
            song = song,
            unknownArtist = app.getString(moe.ouom.neriplayer.common.R.string.music_unknown_artist),
            isLocalFilesAlbum = { album -> LocalFilesPlaylist.matches(album, app) }
        )
    }

    private fun shouldHydrateScanPreviewMetadata(song: SongItem): Boolean {
        return shouldHydrateLocalScanMetadata(
            song = song,
            unknownArtist = app.getString(moe.ouom.neriplayer.common.R.string.music_unknown_artist),
            identityPending = song.stableKey() in _scanPreviewState.value.metadataPendingKeys
        )
    }
}
