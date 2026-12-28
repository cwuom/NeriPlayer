package moe.ouom.neriplayer.data.local.audioimport

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.documentfile.provider.DocumentFile
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.media.metadata.LocalMediaMetadataRecoveryStore
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.local.LocalAudioImportResult
import moe.ouom.neriplayer.data.model.local.LocalAudioScanPhase
import moe.ouom.neriplayer.data.model.local.LocalAudioScanProgress

internal class LocalAudioImportScanIds {
    private val counter = AtomicLong(0L)

    fun next(): Long = counter.incrementAndGet()
}

/** 读取标签之前筛选扫描列出的歌曲；文件夹扫描会为 MediaStore 和目录遍历各调用一次 */
internal fun interface ScannedSongSelection {
    fun select(songs: List<SongItem>): List<SongItem>

    companion object {
        val ALL = ScannedSongSelection { it }
    }
}

internal class LocalAudioImportScanner(private val scanIds: LocalAudioImportScanIds) {
    /** 列出来源内的全部歌曲交给 [selection] 过目，只为留下的歌曲读取标签；[folderUri] 为空时扫描全盘 */
    suspend fun scanSelectedSongs(
        context: Context,
        folderUri: Uri?,
        selection: ScannedSongSelection
    ): LocalAudioImportResult {
        val result = if (folderUri == null) {
            scanDeviceSongs(context, selection = selection)
        } else {
            scanFolderSongs(context, folderUri, selection = selection)
        }
        if (!result.metadataDeferred) return result
        // 手动扫描在预览里补读标签，这里没有预览，导入前就要补齐
        return result.copy(songs = hydrateDeferredSongIdentities(context, result.songs), metadataDeferred = false)
    }

    /** 筛选扫描来自后台刷新，只读文件；未完成的标签写入由应用启动和手动扫描恢复 */
    private suspend fun recoverInterruptedWrites(context: Context, selection: ScannedSongSelection) {
        if (selection === ScannedSongSelection.ALL) {
            LocalMediaMetadataRecoveryStore.recoverInterruptedWrites(context.applicationContext)
        }
    }

    suspend fun scanFolderSongs(
        context: Context,
        folderUri: Uri,
        onProgress: (LocalAudioScanProgress) -> Unit = {},
        selection: ScannedSongSelection = ScannedSongSelection.ALL
    ): LocalAudioImportResult = withContext(Dispatchers.IO) {
        scanFolderSongsInternal(
            context = context,
            folderUri = folderUri,
            onProgress = onProgress,
            selection = selection,
            mediaStoreScan = { progress, paths ->
                scanExternalStorageFolderWithMediaStore(context, folderUri, progress, selection, paths)
            }
        )
    }

    suspend fun scanFolderSongsWithMediaStoreResultForTest(
        context: Context,
        folderUri: Uri,
        mediaStoreResult: LocalAudioImportResult?,
        onProgress: (LocalAudioScanProgress) -> Unit = {}
    ): LocalAudioImportResult = withContext(Dispatchers.IO) {
        scanFolderSongsInternal(
            context = context,
            folderUri = folderUri,
            onProgress = onProgress,
            selection = ScannedSongSelection.ALL,
            mediaStoreScan = { _, _ -> mediaStoreResult }
        )
    }

    private suspend fun scanFolderSongsInternal(
        context: Context,
        folderUri: Uri,
        onProgress: (LocalAudioScanProgress) -> Unit,
        selection: ScannedSongSelection,
        mediaStoreScan: suspend (LocalAudioScanProgressEmitter, MutableMap<String, String>) -> LocalAudioImportResult?
    ): LocalAudioImportResult {
        val scanStartedAt = SystemClock.elapsedRealtime()
        val progress = LocalAudioScanProgressEmitter(
            scanId = scanIds.next(),
            startedAt = scanStartedAt,
            onProgress = onProgress
        )
        NPLogger.d(LOCAL_AUDIO_IMPORT_TAG, "scanFolderSongs start: uri=$folderUri")
        progress.emit(
            phase = LocalAudioScanPhase.PREPARING,
            processed = 0,
            total = 0,
            discoveredSongs = 0,
            visitedDirectories = 0,
            force = true
        )
        awaitScanStage(
            progress = progress,
            phase = LocalAudioScanPhase.PREPARING
        ) {
            recoverInterruptedWrites(context, selection)
        }

        val root = DocumentFile.fromTreeUri(context, folderUri)
        if (root == null) {
            NPLogger.w(LOCAL_AUDIO_IMPORT_TAG, "scanFolderSongs skipped unreadable folder: $folderUri")
            return LocalAudioImportResult(
                songs = emptyList(),
                failedCount = 1,
                completed = false
            )
        }
        val treeDocumentId = configuredManagedDownloadTreeDocumentId()
        val scansManagedDirectory = isManagedDownloadDocumentDirectory(
            context = context,
            documentUri = folderUri,
            treeDocumentId = treeDocumentId,
            displayName = root.name
        )
        // MediaStore 只提供已建立索引的子集，仍需遍历用户选择的目录补齐新复制文件
        val mediaPaths = HashMap<String, String>()
        val mediaStoreResult = if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !scansManagedDirectory
        ) {
            mediaStoreScan(progress, mediaPaths)
        } else {
            null
        }
        val managedDownloadGate = ManagedDownloadCandidatePublicationGate(
            snapshot = loadManagedDownloadSnapshotForScan(
                context = context,
                progress = progress,
                forceRefresh = scansManagedDirectory
            ),
            treeDocumentId = treeDocumentId
        )

        val traversalResult = traverseScanFolder(context, folderUri, root, progress, managedDownloadGate)

        val candidateCount = traversalResult.candidates.size
        val quickSongs = buildFolderScanSongs(context, traversalResult, progress)
        val completion = run {
            completeScannedSongs(
                context = context,
                songs = orderScannedSongs(selection.select(quickSongs)),
                progress = progress,
                visitedDirectories = traversalResult.visitedDirectoryCount,
                knownSidecarReferences = traversalResult.candidates.associate {
                    it.uri.toString() to it.knownSidecarReferences
                }
            )
        }
        val songs = completion.songs
        val failed = traversalResult.failedCount + (candidateCount - quickSongs.size)
        val totalElapsedMs = SystemClock.elapsedRealtime() - scanStartedAt
        NPLogger.d(
            LOCAL_AUDIO_IMPORT_TAG,
            "scanFolderSongs finished: mode=${traversalResult.mode}, songs=${songs.size}, failed=$failed, metadataDeferred=${completion.metadataDeferred}, totalElapsed=${totalElapsedMs}ms"
        )

        val mergedResult = mergeFolderScanResults(
            mediaStoreResult = mediaStoreResult,
            mediaPaths = mediaPaths,
            safResult = LocalAudioImportResult(
                songs = if (completion.metadataDeferred) {
                    distinctSongsPreservingOrder(songs)
                } else {
                    orderScannedSongs(songs)
                },
                failedCount = failed,
                completed = true,
                metadataDeferred = completion.metadataDeferred
            )
        )
        NPLogger.i(
            LOCAL_AUDIO_IMPORT_TAG,
            "scanFolderSongs merged: mediaStore=${mediaStoreResult?.songs?.size}, folder=${songs.size}, " +
                "total=${mergedResult.songs.size}, failed=${mergedResult.failedCount}, completed=${mergedResult.completed}, managedFolder=$scansManagedDirectory"
        )
        progress.emit(
            phase = LocalAudioScanPhase.COMPLETED,
            processed = candidateCount,
            total = candidateCount,
            discoveredSongs = mergedResult.songs.size,
            visitedDirectories = traversalResult.visitedDirectoryCount,
            force = true
        )
        return mergedResult
    }

    /**
     * 全盘扫描设备上的本地音频 (常见音乐格式)
     */
    suspend fun scanDeviceSongs(
        context: Context,
        onProgress: (LocalAudioScanProgress) -> Unit = {},
        selection: ScannedSongSelection = ScannedSongSelection.ALL
    ): LocalAudioImportResult = withContext(Dispatchers.IO) {
        val scanStartedAt = SystemClock.elapsedRealtime()
        val progress = LocalAudioScanProgressEmitter(
            scanId = scanIds.next(),
            startedAt = scanStartedAt,
            onProgress = onProgress
        )
        NPLogger.d(LOCAL_AUDIO_IMPORT_TAG, "scanDeviceSongs start")
        progress.emit(
            phase = LocalAudioScanPhase.PREPARING,
            processed = 0,
            total = 0,
            discoveredSongs = 0,
            visitedDirectories = 0,
            force = true
        )
        awaitScanStage(
            progress = progress,
            phase = LocalAudioScanPhase.PREPARING
        ) {
            recoverInterruptedWrites(context, selection)
        }
        DeviceMediaStoreScan(context, progress, scanStartedAt, selection).scan()
    }
}

private suspend fun traverseScanFolder(
    context: Context,
    folderUri: Uri,
    root: DocumentFile,
    progress: LocalAudioScanProgressEmitter,
    managedDownloadGate: ManagedDownloadCandidatePublicationGate
): FolderTraversalResult {
    val traversalStartedAt = SystemClock.elapsedRealtime()
    val traversalResult = try {
        collectFolderCandidatesWithDocumentsContract(
            context = context,
            folderUri = folderUri,
            rootDisplayName = root.name,
            progress = progress,
            managedDownloadGate = managedDownloadGate
        )
    } catch (error: Exception) {
        if (!shouldFallbackToDocumentFileAfterTraversalFailure(error)) {
            throw error
        }
        NPLogger.w(
            LOCAL_AUDIO_IMPORT_TAG,
            "scanFolderSongs fast traversal unavailable, fallback DocumentFile",
            error
        )
        collectFolderCandidatesWithDocumentFile(
            context = context,
            root = root,
            progress = progress,
            managedDownloadGate = managedDownloadGate
        )
    }
    val traversalElapsedMs = SystemClock.elapsedRealtime() - traversalStartedAt
    NPLogger.d(
        LOCAL_AUDIO_IMPORT_TAG,
        "scanFolderSongs traversal finished: mode=${traversalResult.mode}, directories=${traversalResult.visitedDirectoryCount}, audioCandidates=${traversalResult.candidates.size}, failed=${traversalResult.failedCount}, elapsed=${traversalElapsedMs}ms"
    )
    return traversalResult
}

private suspend fun buildFolderScanSongs(
    context: Context,
    traversalResult: FolderTraversalResult,
    progress: LocalAudioScanProgressEmitter
): List<SongItem> {
    val candidateCount = traversalResult.candidates.size
    progress.emit(
        phase = LocalAudioScanPhase.BUILDING_ENTRIES,
        processed = 0,
        total = candidateCount,
        discoveredSongs = candidateCount,
        visitedDirectories = traversalResult.visitedDirectoryCount,
        force = true
    )
    NPLogger.d(
        LOCAL_AUDIO_IMPORT_TAG,
        "scanFolderSongs builds filename index: candidates=$candidateCount"
    )
    val unknownArtistLabel = context.getString(CoreCommonR.string.music_unknown_artist)
    return buildList {
        traversalResult.candidates.forEachIndexed { index, candidate ->
            currentCoroutineContext().ensureActive()
            runCatching {
                buildQuickFolderScannedSong(
                    candidate = candidate,
                    unknownArtistLabel = unknownArtistLabel
                )
            }.getOrRethrowCancellation {
                NPLogger.w(LOCAL_AUDIO_IMPORT_TAG, "scanFolderSongs skipped ${candidate.uri}: ${it.message}")
            }?.let(::add)
            val processed = index + 1
            progress.emit(
                phase = LocalAudioScanPhase.BUILDING_ENTRIES,
                processed = processed,
                total = candidateCount,
                discoveredSongs = size,
                visitedDirectories = traversalResult.visitedDirectoryCount,
                force = processed == candidateCount
            )
        }
    }
}

internal const val SCAN_WAIT_HEARTBEAT_MS = 500L

internal suspend fun <T> awaitScanStage(
    progress: LocalAudioScanProgressEmitter,
    phase: LocalAudioScanPhase,
    block: suspend () -> T
): T = coroutineScope {
    progress.emitWaitingHeartbeat(phase)
    val pending = async(Dispatchers.IO) { block() }
    while (!pending.isCompleted) {
        withTimeoutOrNull(SCAN_WAIT_HEARTBEAT_MS.milliseconds) {
            pending.join()
        }
        if (!pending.isCompleted) {
            progress.emitWaitingHeartbeat(phase)
        }
    }
    pending.await()
}

internal class LocalAudioScanProgressEmitter(
    private val scanId: Long,
    private val startedAt: Long,
    private val onProgress: (LocalAudioScanProgress) -> Unit
) {
    internal var lastReportedAt = 0L
    internal var phaseStartedAt = startedAt
    internal var currentPhase = LocalAudioScanPhase.PREPARING
    internal var lastProcessed = 0
    internal var lastTotal = 0
    internal var lastDiscoveredSongs = 0
    internal var lastVisitedDirectories = 0

    fun emit(
        phase: LocalAudioScanPhase,
        processed: Int,
        total: Int,
        discoveredSongs: Int,
        visitedDirectories: Int,
        waitingForProvider: Boolean = false,
        force: Boolean = false
    ) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastReportedAt < PROGRESS_REPORT_INTERVAL_MS) {
            return
        }
        lastReportedAt = now
        if (phase != currentPhase) {
            currentPhase = phase
            phaseStartedAt = now
        }
        lastProcessed = processed
        lastTotal = total
        lastDiscoveredSongs = discoveredSongs
        lastVisitedDirectories = visitedDirectories
        try {
            onProgress(
                LocalAudioScanProgress(
                    scanId = scanId,
                    phase = phase,
                    processed = processed,
                    total = total,
                    discoveredSongs = discoveredSongs,
                    visitedDirectories = visitedDirectories,
                    elapsedMs = now - startedAt,
                    phaseElapsedMs = now - phaseStartedAt,
                    waitingForProvider = waitingForProvider
                )
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(TAG, "scan progress callback failed: ${error.message}")
        }
    }

    fun emitWaitingHeartbeat(phase: LocalAudioScanPhase) {
        emit(
            phase = phase,
            processed = lastProcessed,
            total = lastTotal,
            discoveredSongs = lastDiscoveredSongs,
            visitedDirectories = lastVisitedDirectories,
            waitingForProvider = true,
            force = true
        )
    }

    internal companion object {
        const val PROGRESS_REPORT_INTERVAL_MS = 50L
        const val TAG = "LocalAudioScanProgress"
    }
}
