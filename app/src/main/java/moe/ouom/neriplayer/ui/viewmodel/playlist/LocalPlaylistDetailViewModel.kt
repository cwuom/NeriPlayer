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

import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.identity.stableKey
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistDeleteResult
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongDeleteResult
import moe.ouom.neriplayer.data.local.playlist.runLocalPlaylistMutationSafely
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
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
    private val requestEnterSync: (Long) -> Unit = { id ->
        if (AppContainer.isInitialized()) AppContainer.launchPlaylistSourceSync { requestPlaylistEnterAutoSync(id) }
    },
    playlistRepository: () -> LocalPlaylistRepository = { LocalPlaylistRepository.getInstance(application) }
) : AndroidViewModel(application) {
    private companion object {
        const val TAG = "LocalPlaylistDetailVM"
    }

    private val app = application
    private val repo = playlistRepository()

    val uiState: StateFlow<LocalPlaylistDetailUiState>
        field = MutableStateFlow(LocalPlaylistDetailUiState())

    val metadataProcessingState: StateFlow<LocalMetadataProcessingState>
        field = MutableStateFlow(LocalMetadataProcessingState())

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
    private var localDurationRefreshJob: Job? = null

    fun start(id: Long) {
        // 再次进入同一歌单会复用这个 ViewModel 并提前返回，刷新请求要放在前面
        when (id) {
            LocalFilesPlaylist.SYSTEM_ID -> libraryRefresh()?.requestRefresh()
            FavoritesPlaylist.SYSTEM_ID -> refreshFavoriteSubtitles()
            else -> requestEnterSync(id)
        }
        if (playlistId == id && uiState.value.playlist?.id == id) return
        playlistId = id
        playlistCollectJob?.cancel()
        localDurationRefreshJob?.cancel()
        localDurationRefreshJob = null
        metadataProcessingState.value = LocalMetadataProcessingState()
        uiState.value = LocalPlaylistDetailUiState(requestedPlaylistId = id)
        playlistCollectJob = viewModelScope.launch {
            // 歌单已经在内存里时，再从数据库读一遍整张歌单也只会被丢掉
            if (!repo.initializationReadyFlow.value) launch {
                val preview = runCatching { repo.readFastPlaylist(id) }
                    .onFailure { error ->
                        NPLogger.w(TAG, "读取本地歌单首屏快照失败: playlistId=$id", error)
                    }
                    .getOrNull()
                    ?: return@launch
                if (playlistId != id || uiState.value.isResolved || uiState.value.playlist != null) return@launch
                uiState.value = uiState.value.copy(
                    playlist = preview,
                    requestedPlaylistId = id
                )
            }
            if (!repo.awaitInitialized()) {
                if (playlistId != id) return@launch
                NPLogger.e(TAG, "本地歌单仓库初始化失败，无法打开歌单: playlistId=$id")
                uiState.value = uiState.value.copy(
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
                uiState.value = LocalPlaylistDetailUiState(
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

    private fun refreshFavoriteSubtitles() {
        if (!AppContainer.isInitialized()) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (!repo.awaitInitialized()) return@launch
                repo.fillMissingFavoriteSubtitles { ids ->
                    AppContainer.neteasePlaylistCacheRepo.findSongs(ids, emptyList())
                        .mapNotNull { (song, _) -> song.subtitle?.let { song.id to it } }.toMap()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                NPLogger.w(TAG, "从歌单缓存补全收藏歌曲副标题失败", error)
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
                val deletion = deleteDownloadedSongsAndLibraryEntries(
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

    /** 写完或写不进去都会调 [onFinished]，这时 [uiState] 已经是保存后的样子 */
    fun reorderSongs(newOrder: List<SongIdentity>, onFinished: () -> Unit) {
        viewModelScope.launch {
            runLocalPlaylistMutationSafely("reorderSongs") { repo.reorderSongs(playlistId, newOrder) }
            onFinished()
        }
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

    private fun launchPlaylistMutation(
        operation: String,
        mutation: suspend () -> Unit
    ) {
        viewModelScope.launch {
            runLocalPlaylistMutationSafely(operation, mutation)
        }
    }
}
