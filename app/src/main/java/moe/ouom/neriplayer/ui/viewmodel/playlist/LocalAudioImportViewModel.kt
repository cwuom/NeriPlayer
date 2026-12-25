package moe.ouom.neriplayer.ui.viewmodel.playlist

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.audioimport.LocalAudioImportManager
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.runLocalPlaylistMutationSafely
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.local.refresh.LocalLibraryAutoRefresh
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.local.LocalAudioImportResult
import moe.ouom.neriplayer.data.model.local.LocalAudioScanPhase
import moe.ouom.neriplayer.data.model.local.LocalAudioScanProgress
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.stableKey

data class LocalAudioImportUiResult(
    val importedCount: Int,
    val failedCount: Int,
    val addedSongs: List<SongItem> = emptyList(),
    val createdPlaylist: LocalPlaylist? = null
)

/** 最近一次完成的扫描；[folderUri] 为空表示全盘扫描 */
private class CompletedLibraryScan(val folderUri: Uri?, val songs: List<SongItem>)

/**
 * 把设备上的音频导入本地库：扫描、预览、勾选、写入
 *
 * 「文件夹」页发起扫描，扫描结果页负责预览，两个页面要拿到同一个实例
 */
class LocalAudioImportViewModel @JvmOverloads constructor(
    application: Application,
    private val libraryRefresh: () -> LocalLibraryAutoRefresh? = {
        if (AppContainer.isInitialized()) AppContainer.localLibraryAutoRefresh else null
    },
    private val scanner: LocalAudioScanner = LocalAudioScanner.Device(application),
    playlistRepository: () -> LocalPlaylistRepository = { LocalPlaylistRepository.getInstance(application) }
) : AndroidViewModel(application) {
    private companion object {
        const val TAG = "LocalAudioImportVM"
        const val HYDRATION_BATCH_SIZE = 32
        const val HYDRATION_PARALLELISM = 8
        const val METADATA_WAIT_MS = 120_000L
    }

    private val app = application
    private val repo by lazy(playlistRepository)

    private val _previewState = MutableStateFlow(LocalScanPreviewState())
    val previewState: StateFlow<LocalScanPreviewState> = _previewState

    private val _importingDevice = MutableStateFlow(false)
    val importingDevice: StateFlow<Boolean> = _importingDevice

    private var scanJob: Job? = null
    private var hydrationJob: Job? = null
    private var durationRefreshJob: Job? = null
    private var scanSessionId: Long = 0L
    private var completedScan: CompletedLibraryScan? = null

    /** 打开「文件夹」页：找一遍导入过的位置里有没有新文件，再补上缺失的歌曲时长 */
    fun onFolderPageOpened() {
        libraryRefresh()?.requestRefresh()
        if (durationRefreshJob != null) return
        durationRefreshJob = viewModelScope.launch(Dispatchers.IO) {
            if (!repo.awaitInitialized()) return@launch
            val candidates = LocalFilesPlaylist.firstOrNull(repo.playlists.value)?.songs.orEmpty()
                .distinctBy(SongItem::stableKey)
                .filter(::shouldScheduleLocalDurationRefresh)
            if (candidates.isEmpty()) return@launch
            runCatching { repo.refreshMissingLocalSongDurations(candidates) }.onFailure { error ->
                if (error is CancellationException) throw error
                NPLogger.w(TAG, "后台补全本地歌曲时长失败: songs=${candidates.size}", error)
            }
        }
    }

    /** [folderUri] 为空时扫描整个设备；新的扫描会顶掉还没结束的上一次 */
    fun scan(folderUri: Uri?, onResult: (LocalAudioImportResult) -> Unit) {
        cancelScan()
        completedScan = null
        val sessionId = scanSessionId
        val startedAt = SystemClock.elapsedRealtime()
        _previewState.value = LocalScanPreviewState(visible = true, isScanning = true)
        NPLogger.d(TAG, "start scan session=$sessionId")
        scanJob = viewModelScope.launch {
            try {
                val result = scanner.scan(folderUri) { progress -> publishScanProgress(sessionId, progress) }
                if (scanSessionId != sessionId) return@launch
                NPLogger.d(
                    TAG,
                    "scan action finished: session=$sessionId, songs=${result.songs.size}, failed=${result.failedCount}, " +
                        "completed=${result.completed}, elapsed=${SystemClock.elapsedRealtime() - startedAt}ms"
                )
                // 没扫完的结果不能拿来导入，直接收起预览，由调用方说明原因
                if (result.completed) showScanResult(sessionId, folderUri, result, startedAt) else clearPreview()
                onResult(result)
            } finally {
                if (scanSessionId == sessionId) {
                    _previewState.value = _previewState.value.copy(isScanning = false)
                }
            }
        }
    }

    private fun publishScanProgress(sessionId: Long, progress: LocalAudioScanProgress) {
        if (scanSessionId != sessionId) return
        _previewState.value = _previewState.value.copy(scanProgress = progress)
    }

    private suspend fun showScanResult(
        sessionId: Long,
        folderUri: Uri?,
        result: LocalAudioImportResult,
        startedAt: Long
    ) {
        completedScan = CompletedLibraryScan(folderUri, result.songs)
        libraryRefresh()?.onScanCompleted(folderUri, result.songs)
        val options = _previewState.value
        val playlists = repo.playlists.value.toList()
        val progress = LocalAudioScanProgress(
            scanId = options.scanProgress.scanId,
            phase = LocalAudioScanPhase.COMPLETED,
            processed = result.songs.size,
            total = result.songs.size,
            discoveredSongs = result.songs.size,
            elapsedMs = SystemClock.elapsedRealtime() - startedAt
        )
        val prepared = withContext(Dispatchers.Default) {
            buildLocalScanPreviewState(
                songs = result.songs,
                localPlaylists = playlists,
                options = options,
                metadataPendingKeys = if (result.metadataDeferred) {
                    result.songs.mapTo(LinkedHashSet()) { it.stableKey() }
                } else {
                    emptySet()
                },
                selectedKeys = null,
                progress = progress,
                hasMeaningfulMetadata = ::hasMeaningfulMetadata
            )
        }
        if (scanSessionId != sessionId) return
        // 歌词、翻译和罗马字在播放或编辑时按需读取, 不阻塞扫描结果
        _previewState.value = prepared
        if (result.metadataDeferred) hydratePreviewMetadata(sessionId, prepared.songs)
    }

    private fun cancelScan() {
        scanSessionId += 1
        scanJob?.cancel()
        hydrationJob?.cancel()
        scanJob = null
        hydrationJob = null
    }

    /** 离开扫描结果页；还在扫描时一并停掉 */
    fun clearPreview() {
        cancelScan()
        completedScan = null
        _previewState.value = LocalScanPreviewState()
    }

    fun updateQuery(query: String) {
        _previewState.value = _previewState.value.copy(query = query)
    }

    fun updateSelection(selectedKeys: Set<String>) {
        _previewState.value = _previewState.value.copy(selectedKeys = selectedKeys)
    }

    fun updateMetadataOnly(metadataOnly: Boolean) {
        updateFilter(_previewState.value.copy(metadataOnly = metadataOnly))
    }

    fun updateHideExistingSongs(hide: Boolean) {
        updateFilter(_previewState.value.copy(hideExistingLocalPlaylistSongs = hide))
    }

    fun updateHideDuplicateSongs(hide: Boolean) {
        updateFilter(_previewState.value.copy(hideDuplicateMetadataSongs = hide))
    }

    /** 被筛选藏起来的歌曲要同时取消勾选，否则会在用户看不见的情况下被导入 */
    private fun updateFilter(filtered: LocalScanPreviewState) {
        val hiddenKeys = scanPreviewHiddenKeys(
            songs = filtered.songs,
            pendingKeys = filtered.metadataPendingKeys,
            options = filtered,
            existingLocalPlaylistKeys = filtered.existingLocalPlaylistKeys,
            duplicateMetadataKeys = filtered.duplicateMetadataKeys,
            hasMeaningfulMetadata = ::hasMeaningfulMetadata
        )
        _previewState.value = filtered.copy(selectedKeys = filtered.selectedKeys - hiddenKeys)
    }

    private fun hydratePreviewMetadata(sessionId: Long, songs: List<SongItem>) {
        val candidates = songs.filter(::needsMetadataHydration)
        if (candidates.isEmpty()) return
        val dispatcher = Dispatchers.IO.limitedParallelism(HYDRATION_PARALLELISM)
        val failureCount = AtomicInteger()
        val firstFailure = AtomicReference<Exception?>()
        hydrationJob = viewModelScope.launch {
            try {
                candidates.chunked(HYDRATION_BATCH_SIZE).forEach { batch ->
                    val hydrated = coroutineScope {
                        batch.map { song ->
                            async(dispatcher) {
                                try {
                                    scanner.hydrate(song)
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
                    if (!isActive || scanSessionId != sessionId) return@launch
                    _previewState.value = applyHydratedSongsToScanPreview(
                        state = _previewState.value,
                        hydratedSongs = hydrated,
                        progress = _previewState.value.scanProgress,
                        targetKeys = batch.map(SongItem::stableKey),
                        hasMeaningfulMetadata = ::hasMeaningfulMetadata
                    )
                }
            } finally {
                // 扫描可能有上万首，逐首记会淹没日志，只留数量和第一个原因
                firstFailure.get()?.let { error ->
                    NPLogger.w(TAG, "扫描预览补全本地歌曲失败: session=$sessionId, failed=${failureCount.get()}/${candidates.size}", error)
                }
            }
        }
    }

    /** 导入到本地库，歌曲会按所在目录出现在「文件夹」里 */
    fun importSongs(songs: List<SongItem>, onResult: (LocalAudioImportUiResult) -> Unit) {
        // 界面随后就会清空扫描预览，先取出这次扫描列出的全部文件
        val scan = completedScan
        launchImport("importScannedSongs", songs, onResult) {
            val import = suspend { repo.addScannedSongsToLocalFilesPlaylistWithResult(songs) }
            val added = scan?.let { libraryRefresh()?.importScan(it.folderUri, it.songs, songs, import) } ?: import()
            LocalAudioImportUiResult(added.addedCount, failedCount = 0, addedSongs = added.addedSongs)
        }
    }

    /**
     * 扫描整台设备并把找到的歌全部导入，中途离开页面也会做完
     *
     * 没有歌可以导入时只调用 [onScanned]
     */
    fun importDevice(onScanned: (LocalAudioImportResult) -> Unit, onImported: (LocalAudioImportUiResult) -> Unit) {
        if (_importingDevice.value) return
        _importingDevice.value = true
        scan(folderUri = null) { result ->
            onScanned(result)
            if (result.completed && result.songs.isNotEmpty()) importScanned(result.songs, onImported) else finishDeviceImport()
        }
        scanJob?.invokeOnCompletion { cause -> if (cause != null) _importingDevice.value = false }
    }

    private fun importScanned(found: List<SongItem>, onImported: (LocalAudioImportUiResult) -> Unit) {
        viewModelScope.launch {
            // 歌名、歌手在扫描之后才补齐，等补完再写进本地库
            withTimeoutOrNull(METADATA_WAIT_MS) { previewState.first { it.metadataPendingKeys.isEmpty() } }
            importSongs(previewState.value.songs.ifEmpty { found }) { imported ->
                finishDeviceImport()
                onImported(imported)
            }
        }
    }

    private fun finishDeviceImport() {
        _importingDevice.value = false
        clearPreview()
    }

    fun createPlaylist(name: String, songs: List<SongItem>, onResult: (LocalAudioImportUiResult) -> Unit) {
        launchImport("createPlaylistWithScannedSongs", songs, onResult) {
            val playlist = repo.createPlaylistWithScannedSongs(name, songs)
            LocalAudioImportUiResult(playlist.songs.size, failedCount = 0, playlist.songs.toList(), playlist)
        }
    }

    fun addToPlaylist(playlistId: Long, songs: List<SongItem>, onResult: (LocalAudioImportUiResult) -> Unit) {
        launchImport("addScannedSongsToPlaylist", songs, onResult) {
            val added = repo.addScannedSongsToPlaylistWithResult(playlistId, songs)
            LocalAudioImportUiResult(added.addedCount, failedCount = 0, addedSongs = added.addedSongs)
        }
    }

    private fun launchImport(
        operation: String,
        songs: List<SongItem>,
        onResult: (LocalAudioImportUiResult) -> Unit,
        import: suspend () -> LocalAudioImportUiResult
    ) {
        viewModelScope.launch {
            val failed = LocalAudioImportUiResult(importedCount = 0, failedCount = songs.size)
            onResult(runLocalPlaylistMutationSafely(operation, import).getOrDefault(failed))
        }
    }

    private fun hasMeaningfulMetadata(song: SongItem): Boolean = hasMeaningfulLocalScanMetadata(
        song = song,
        unknownArtist = app.getString(CoreCommonR.string.music_unknown_artist),
        isLocalFilesAlbum = { album -> LocalFilesPlaylist.matches(album, app) }
    )

    private fun needsMetadataHydration(song: SongItem): Boolean = shouldHydrateLocalScanMetadata(
        song = song,
        unknownArtist = app.getString(CoreCommonR.string.music_unknown_artist),
        identityPending = song.stableKey() in _previewState.value.metadataPendingKeys
    )
}

/** 读取设备上的音频文件，测试里换成内存实现 */
interface LocalAudioScanner {
    /** [folderUri] 为空表示整个设备 */
    suspend fun scan(folderUri: Uri?, onProgress: (LocalAudioScanProgress) -> Unit): LocalAudioImportResult

    suspend fun hydrate(song: SongItem): SongItem?

    class Device(private val application: Application) : LocalAudioScanner {
        override suspend fun scan(folderUri: Uri?, onProgress: (LocalAudioScanProgress) -> Unit): LocalAudioImportResult =
            if (folderUri == null) {
                LocalAudioImportManager.scanDeviceSongs(application, onProgress)
            } else {
                LocalAudioImportManager.scanFolderSongs(application, folderUri, onProgress)
            }

        override suspend fun hydrate(song: SongItem): SongItem? =
            LocalAudioImportManager.hydrateLocalSongIdentityMetadata(context = application, song = song)
    }
}
