package moe.ouom.neriplayer.core.player.download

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
 * File: moe.ouom.neriplayer.core.player.download/AudioDownloadManager
 * Created: 2025/8/20
 */

import android.content.Context
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Semaphore
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.network.DownloadNetworkPolicyTracker
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadReferenceOwnership
import moe.ouom.neriplayer.core.download.resource.permit.DownloadTransferPermitRegistry
import moe.ouom.neriplayer.core.download.resource.watchdog.DownloadTransferWatchdog
import moe.ouom.neriplayer.core.player.download.batch.AudioDownloadBatchCoordinator
import moe.ouom.neriplayer.core.player.download.cover.AudioDownloadCoverCoordinator
import moe.ouom.neriplayer.core.player.download.cover.COVER_DOWNLOAD_MAX_ATTEMPTS
import moe.ouom.neriplayer.core.player.download.cover.COVER_DOWNLOAD_RETRY_DELAY_MS
import moe.ouom.neriplayer.core.player.download.cover.MAX_COVER_RESPONSE_BYTES
import moe.ouom.neriplayer.core.player.download.network.AudioDownloadHttpClient
import moe.ouom.neriplayer.core.player.download.network.DownloadNetworkRecoveryMonitor
import moe.ouom.neriplayer.core.player.download.network.DownloadParallelismController
import moe.ouom.neriplayer.core.player.download.network.DownloadRetrySignal
import moe.ouom.neriplayer.core.player.download.network.MAX_DOWNLOAD_PARALLELISM
import moe.ouom.neriplayer.core.player.download.network.resolveBatchDownloadWorkerCountImpl
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferenceRegistry
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferences
import moe.ouom.neriplayer.core.player.download.playback.AudioDownloadPlaybackCoordinator
import moe.ouom.neriplayer.core.player.download.playback.LocalPlaybackReferenceResolution
import moe.ouom.neriplayer.core.player.download.playback.getLyricsBundleFastImpl
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressPublisher
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressStore
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadAttemptFailure
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadAttemptPreparation
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadAttempts
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCoreCommit
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadPayloadTransfer
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadSongExecution
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadTransferCycle
import moe.ouom.neriplayer.core.player.download.sidecar.AudioDownloadSidecars
import moe.ouom.neriplayer.core.player.download.transfer.AudioDownloadFileTransfer
import moe.ouom.neriplayer.core.player.download.transfer.AudioDownloadHlsTransfer
import moe.ouom.neriplayer.core.player.download.transfer.AudioHlsResumeStore
import moe.ouom.neriplayer.core.player.download.transfer.DOWNLOAD_READ_BUFFER_BYTES
import moe.ouom.neriplayer.core.player.download.transfer.MAX_HLS_PLAYLIST_BYTES
import moe.ouom.neriplayer.core.player.download.transfer.MAX_HLS_SEGMENT_BYTES
import moe.ouom.neriplayer.core.player.download.transfer.YOUTUBE_DOWNLOAD_PREFERRED_CHUNK_SIZE_BYTES
import moe.ouom.neriplayer.data.local.media.source.ResolvedLocalMediaSource
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.BatchDownloadProgress
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.data.model.settings.download.DEFAULT_DOWNLOAD_PARALLELISM
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection

/**
 * 音频下载管理器: 解析来源 (网易云 / Bilibili) 并保存到本地目录
 * - 不依赖系统 DownloadManager, 直接用共享 OkHttpClient, 实现自定义 Header 与代理
 * - 默认保存路径: /Android/data/<package>/files/Music/NeriPlayer/<Artist - Title>.<ext>
 * - 支持通过 SAF 将下载目录切换到自定义文件夹
 */
object AudioDownloadManager {
    const val DEFAULT_MAX_CONCURRENT_DOWNLOADS = DEFAULT_DOWNLOAD_PARALLELISM
    internal const val SOURCE_RESOLVE_PARALLELISM = 10
    internal const val CORE_COMMIT_PARALLELISM = 2
    internal const val BATCH_COMPLETION_CALLBACK_PARALLELISM = 2
    internal const val PROGRESS_EVENT_BUFFER_CAPACITY = 64

    /** core 提交和目录索引发布之间允许播放入口复用已校验引用的最长时间 */
    internal const val COMPLETED_AUDIO_REFERENCE_RETENTION_MS = 2 * 60 * 1_000L
    internal const val COMPLETED_AUDIO_REFERENCE_MAX_ENTRIES = 512

    internal val progressStore = AudioDownloadProgressStore(PROGRESS_EVENT_BUFFER_CAPACITY)
    val progressFlow: StateFlow<DownloadProgress?> = progressStore.progressFlow
    val progressEvents: SharedFlow<DownloadProgress> = progressStore.progressEvents
    val batchProgressFlow: StateFlow<BatchDownloadProgress?> = progressStore.batchProgressFlow

    internal val sourceResolveSemaphore = Semaphore(SOURCE_RESOLVE_PARALLELISM)
    internal val coreCommitSemaphore = Semaphore(CORE_COMMIT_PARALLELISM)

    internal val transferPermitRegistry = DownloadTransferPermitRegistry(
        maxParallelism = MAX_DOWNLOAD_PARALLELISM
    )

    private val downloadParallelism = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DownloadParallelismController(transferPermitRegistry)
    }
    internal val transferWatchdog = DownloadTransferWatchdog(transferPermitRegistry)
    internal val completedAudioReferenceRegistry = AudioDownloadReferenceRegistry(
        retentionMs = COMPLETED_AUDIO_REFERENCE_RETENTION_MS,
        maxEntries = COMPLETED_AUDIO_REFERENCE_MAX_ENTRIES
    )

    internal val referenceOwnership = AudioDownloadReferenceOwnership()

    /** operation 注册表同时保护生命周期、暂停标记和活动网络调用 */
    internal val operationRegistry = AudioDownloadOperationRegistry(referenceOwnership)

    internal val downloadNetworkPolicyTracker = DownloadNetworkPolicyTracker()

    internal val hlsResumeStore = AudioHlsResumeStore(
        checkpointFileFor = ManagedDownloadStorage::buildWorkingHlsCheckpointFile,
        readBufferBytes = DOWNLOAD_READ_BUFFER_BYTES.toInt()
    )

    internal val httpClient = AudioDownloadHttpClient()

    internal val cancellation = AudioDownloadCancellation(
        operationRegistry = operationRegistry,
        progressStore = progressStore,
        hlsResumeStore = hlsResumeStore
    )

    internal val progressPublisher = AudioDownloadProgressPublisher(
        operationRegistry = operationRegistry,
        progressStore = progressStore,
        transferPermitRegistry = transferPermitRegistry
    )

    internal val references = AudioDownloadReferences(
        operationRegistry = operationRegistry,
        completedAudioReferenceRegistry = completedAudioReferenceRegistry
    )

    internal val retrySignal = DownloadRetrySignal(
        cancellation = cancellation
    )

    internal val networkRecovery = DownloadNetworkRecoveryMonitor(
        httpClient = httpClient,
        retrySignal = retrySignal,
        downloadNetworkPolicyTracker = downloadNetworkPolicyTracker
    )

    internal val hlsTransfer = AudioDownloadHlsTransfer(
        hooks = AudioDownloadManagerTransferPort,
        hlsResumeStore = hlsResumeStore,
        maxPlaylistBytes = MAX_HLS_PLAYLIST_BYTES,
        maxSegmentBytes = MAX_HLS_SEGMENT_BYTES,
        readBufferBytes = DOWNLOAD_READ_BUFFER_BYTES.toInt()
    )

    internal val fileTransfer = AudioDownloadFileTransfer(
        hooks = AudioDownloadManagerTransferPort,
        readBufferBytes = DOWNLOAD_READ_BUFFER_BYTES,
        preferredChunkSizeBytes = YOUTUBE_DOWNLOAD_PREFERRED_CHUNK_SIZE_BYTES
    )

    private val coverCoordinatorLazy = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AudioDownloadCoverCoordinator(
            maxAttempts = COVER_DOWNLOAD_MAX_ATTEMPTS,
            retryDelayMs = COVER_DOWNLOAD_RETRY_DELAY_MS,
            maxResponseBytes = MAX_COVER_RESPONSE_BYTES,
            ensureNotCancelled = { key, stage, session, attempt, active, operationId ->
                cancellation.ensureSongDownloadNotCancelled(
                    songKey = key,
                    stage = stage,
                    batchSessionId = session,
                    attemptId = attempt,
                    operationId = operationId,
                    requireActiveAttempt = active
                )
            },
            executeTrackedCall = { request, songKey, operationId, active, block ->
                cancellation.executeTrackedCall(
                    client = httpClient.client,
                    request = request,
                    songKey = songKey,
                    operationId = operationId,
                    requireActiveAttempt = active,
                    block = block
                )
            },
            commitCover = { coverContext, bytes, fileName, mimeType,
                            key, session, attempt, active, operation ->
                cancellation.withNetworkPolicyMutationPermit(
                    songKey = key,
                    stage = "cover_commit",
                    batchSessionId = session,
                    attemptId = attempt,
                    operationId = operation,
                    requireActiveAttempt = active
                ) {
                    ManagedDownloadStorage.commitCoverBytes(
                        context = coverContext,
                        bytes = bytes,
                        fileName = fileName,
                        mimeType = mimeType
                    )?.reference
                }
            },
            rememberPartial = { key, partialOperationId, partialReferences ->
                references.rememberPartialSidecarReferences(
                    songKey = key,
                    sidecarReferences = partialReferences,
                    operationId = partialOperationId
                )
            }
        )
    }

    internal val coverCoordinator by coverCoordinatorLazy

    private val playbackCoordinatorLazy = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AudioDownloadPlaybackCoordinator(
            completedAudioReferenceRegistry = completedAudioReferenceRegistry,
            isSongDownloadActive = operationRegistry::isSongDownloadActive,
            directoryMutationWaitMs = 1_200L,
            tag = AUDIO_DOWNLOAD_TAG
        )
    }

    internal val playbackCoordinator by playbackCoordinatorLazy

    internal val batchCoordinator by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AudioDownloadBatchCoordinator(
            latestProgressByOperation = progressStore.latestProgressByOperation,
            latestProgressEvents = progressStore.latestProgressEvents,
            maxCompletionCallbacks = BATCH_COMPLETION_CALLBACK_PARALLELISM,
            hooks = object : AudioDownloadBatchCoordinator.Hooks {
                override fun startBatchSession(): Long =
                    progressStore.startBatchSession()

                override fun isBatchSessionCurrent(batchSessionId: Long?): Boolean =
                    progressStore.isBatchSessionCurrent(batchSessionId)

                override fun finishBatchSession(batchSessionId: Long) {
                    progressStore.finishBatchSession(batchSessionId)
                }

                override fun updateBatchProgressForSession(
                    batchSessionId: Long,
                    progress: BatchDownloadProgress?
                ) {
                    progressStore.updateBatchProgressForSession(
                        batchSessionId,
                        progress
                    )
                }

                override fun isAllDownloadsCancelled(): Boolean = cancellation.isAllDownloadsCancelled()

                override fun resetCancelFlag() {
                    cancellation.resetCancelFlag()
                }

                override fun resolveWorkerCount(
                    songCount: Int,
                    requestedParallelism: Int
                ): Int = resolveBatchDownloadWorkerCountImpl(
                    songCount = songCount,
                    requestedParallelism = requestedParallelism
                )

                override fun shouldPreserveArtifactsForNetworkPolicy(
                    songKey: String
                ): Boolean = operationRegistry.isNetworkPolicyPaused(songKey)

                override suspend fun downloadSong(
                    context: Context,
                    song: SongItem,
                    batchSessionId: Long,
                    attemptId: Long?
                ) {
                    songExecution.downloadSongOnIo(
                        context = context,
                        song = song,
                        batchSessionId = batchSessionId,
                        attemptId = attemptId
                    )
                }
            },
            tag = AUDIO_DOWNLOAD_TAG
        )
    }

    internal val preparation = AudioDownloadAttemptPreparation(
        cancellation = cancellation,
        progressPublisher = progressPublisher,
        hlsResumeStore = hlsResumeStore,
        sourceResolveSemaphore = sourceResolveSemaphore
    )

    internal val failure = AudioDownloadAttemptFailure(
        cancellation = cancellation,
        progressPublisher = progressPublisher,
        retrySignal = retrySignal,
        references = references,
        httpClient = httpClient,
        operationRegistry = operationRegistry,
        progressStore = progressStore,
        hlsResumeStore = hlsResumeStore
    )

    internal val transferCycle = AudioDownloadTransferCycle(
        transferPermitRegistry = transferPermitRegistry,
        downloadParallelism = downloadParallelism
    )

    internal val payloadTransfer = AudioDownloadPayloadTransfer(
        httpClient = httpClient,
        fileTransfer = fileTransfer,
        hlsTransfer = hlsTransfer
    )

    internal val coreCommit = AudioDownloadCoreCommit(
        cancellation = cancellation,
        progressPublisher = progressPublisher,
        operationRegistry = operationRegistry,
        hlsResumeStore = hlsResumeStore
    )

    internal val attempts = AudioDownloadAttempts(
        cancellation = cancellation,
        progressPublisher = progressPublisher,
        references = references,
        preparation = preparation,
        failure = failure,
        transferCycle = transferCycle,
        payloadTransfer = payloadTransfer,
        coreCommit = coreCommit,
        operationRegistry = operationRegistry,
        progressStore = progressStore,
        transferWatchdog = transferWatchdog,
        coreCommitSemaphore = coreCommitSemaphore
    )

    internal val songExecution = AudioDownloadSongExecution(
        cancellation = cancellation,
        references = references,
        failure = failure,
        attempts = attempts,
        operationRegistry = operationRegistry,
        progressStore = progressStore,
        playbackCoordinator = playbackCoordinatorLazy
    )

    internal val sidecars = AudioDownloadSidecars(
        cancellation = cancellation,
        references = references,
        operationRegistry = operationRegistry,
        completedAudioReferenceRegistry = completedAudioReferenceRegistry,
        coverCoordinator = coverCoordinatorLazy
    )

    fun isSongDownloadActive(songKey: String): Boolean = operationRegistry.isSongDownloadActive(songKey)

    fun initialize(context: Context) = networkRecovery.initialize(context)

    internal fun currentDownloadParallelism(context: Context): Int = downloadParallelism.value.current(context)

    internal fun publishDownloadParallelism(configuredValue: Int) = downloadParallelism.value.publish(configuredValue)

    fun notifyRecoveryOpportunity(reason: String) = networkRecovery.notifyRecoveryOpportunity(reason)

    fun cancelActiveYouTubeDownloads() = cancellation.cancelActiveYouTubeDownloads()

    /** 迁移或切换下载根后，主动丢弃仍指向旧目录的内存桥接引用 */
    fun invalidateCompletedAudioReference(song: SongItem) = completedAudioReferenceRegistry.invalidateCompletedAudioReference(song)

    /**
     * core 音频已经完成校验但全局完成回调尚未消费引用时, 播放入口也要能立即读取
     */
    fun peekCompletedAudioReference(
        songKey: String
    ): moe.ouom.neriplayer.core.download.StoredEntry? =
        completedAudioReferenceRegistry.peekCompletedAudioReference(songKey)

    /** 允许播放列表使用提交时刚写入的 URI, 即使稳定身份字段尚未同步 */
    fun peekCompletedAudioReference(song: SongItem): moe.ouom.neriplayer.core.download.StoredEntry? =
        completedAudioReferenceRegistry.peekCompletedAudioReference(song)

    suspend fun downloadSong(
        context: Context,
        song: SongItem,
        batchSessionId: Long? = null,
        attemptId: Long? = null,
        operationId: String? = null,
        downloadAudioQuality: DownloadAudioQualitySelection? = null,
        forceFreshTransfer: Boolean = false
    ) = songExecution.downloadSong(
        context = context,
        song = song,
        batchSessionId = batchSessionId,
        attemptId = attemptId,
        operationId = operationId,
        downloadAudioQuality = downloadAudioQuality,
        forceFreshTransfer = forceFreshTransfer
    )

    /** 批量下载歌单中的所有歌曲 */
    suspend fun downloadPlaylist(
        context: Context,
        songs: List<SongItem>,
        maxConcurrentDownloads: Int = DEFAULT_MAX_CONCURRENT_DOWNLOADS,
        songAttemptIds: Map<String, Long> = emptyMap(),
        onSongStarted: suspend (SongItem) -> Unit = {},
        onSongCompleted: suspend (SongItem) -> Unit = {},
        onSongFailed: suspend (SongItem, Throwable) -> Unit = { _, _ -> },
        onSongCancelled: suspend (SongItem) -> Unit = {},
        onSongPausedForNetworkPolicy: suspend (SongItem) -> Unit = {}
    ) = batchCoordinator.downloadPlaylist(
        context = context,
        songs = songs,
        maxConcurrentDownloads = maxConcurrentDownloads,
        songAttemptIds = songAttemptIds,
        onSongStarted = onSongStarted,
        onSongCompleted = onSongCompleted,
        onSongFailed = onSongFailed,
        onSongCancelled = onSongCancelled,
        onSongPausedForNetworkPolicy = onSongPausedForNetworkPolicy
    )

    /** 取消下载 */
    fun cancelSongDownload(songKey: String) = cancellation.cancelSongDownload(songKey)

    /** 取消下载 */
    fun cancelDownload() = cancellation.cancelDownload()

    fun pauseDownloadsForNetworkPolicy(songKeys: Collection<String>) = cancellation.pauseDownloadsForNetworkPolicy(songKeys)

    /** 系统执行宿主被外部停止时保留工作文件，供后续恢复 */
    fun pauseSongDownloadForExecutionHost(songKey: String) = cancellation.pauseSongDownloadForExecutionHost(songKey)

    fun isDownloadPausedForNetworkPolicy(songKey: String): Boolean = operationRegistry.isNetworkPolicyPaused(songKey)

    /** 重置取消标志 */
    fun resetCancelFlag() = cancellation.resetCancelFlag()

    fun clearNetworkPolicyPause(songKeys: Collection<String>) = operationRegistry.removeNetworkPolicyPaused(songKeys)

    fun getLocalPlaybackUri(context: Context, song: SongItem): String? =
        playbackCoordinator.getLocalPlaybackUri(context, song)

    suspend fun resolvePermittedLocalPlaybackUri(
        context: Context,
        song: SongItem,
        rawLocalReference: String?,
        sourceContext: ResolvedLocalMediaSource? = null
    ): String? = playbackCoordinator.resolvePermittedLocalPlaybackUri(
        context = context,
        song = song,
        rawLocalReference = rawLocalReference,
        sourceContext = sourceContext
    )

    suspend fun resolvePermittedLocalPlayback(
        context: Context,
        song: SongItem,
        rawLocalReference: String?,
        sourceContext: ResolvedLocalMediaSource? = null
    ): LocalPlaybackReferenceResolution = playbackCoordinator.resolvePermittedLocalPlayback(
        context = context,
        song = song,
        rawLocalReference = rawLocalReference,
        sourceContext = sourceContext
    )

    fun resolveIndexedLocalPlaybackReference(
        context: Context,
        song: SongItem
    ): LocalPlaybackReferenceResolution = playbackCoordinator.resolveIndexedLocalPlaybackReference(
        context = context,
        song = song
    )

    fun mayHaveIndexedLocalDownload(context: Context, song: SongItem): Boolean =
        playbackCoordinator.mayHaveIndexedLocalDownload(context, song)

    fun hasLocalDownload(context: Context, song: SongItem): Boolean =
        playbackCoordinator.hasLocalDownload(context, song)

    /**
     * 只读取已驻留下载索引，供滚动列表恢复已有封面，避免触发目录扫描
     */
    fun peekLocalCoverUri(song: SongItem): String? =
        playbackCoordinator.peekLocalCoverUri(song)

    /** 解析下载歌曲对应的本地封面, 供离线 UI 兜底使用 */
    fun getLocalCoverUri(
        context: Context,
        song: SongItem,
        resolveLocalMediaFallback: Boolean = true
    ): String? = playbackCoordinator.getLocalCoverUri(
        context = context,
        song = song,
        resolveLocalMediaFallback = resolveLocalMediaFallback
    )

    fun getLyricContent(context: Context, song: SongItem): String? =
        ManagedDownloadStorage.readLyrics(context, song, translated = false)

    fun getLyricsBundle(
        context: Context,
        song: SongItem
    ): moe.ouom.neriplayer.core.download.DownloadedLyricsBundle =
        ManagedDownloadStorage.readLyricsBundle(context, song)

    fun getLyricsBundleFast(
        context: Context,
        song: SongItem,
        allowColdSafProbe: Boolean = true
    ): moe.ouom.neriplayer.core.download.DownloadedLyricsBundle = getLyricsBundleFastImpl(context, song, allowColdSafProbe)

    fun getTranslatedLyricContent(context: Context, song: SongItem): String? =
        ManagedDownloadStorage.readLyrics(context, song, translated = true)

    fun getRomanizedLyricContent(context: Context, song: SongItem): String? =
        ManagedDownloadStorage.readRomanizedLyrics(context, song)
}
