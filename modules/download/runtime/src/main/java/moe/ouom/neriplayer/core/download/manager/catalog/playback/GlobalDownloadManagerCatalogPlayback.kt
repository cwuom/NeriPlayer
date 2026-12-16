package moe.ouom.neriplayer.core.download.manager.catalog.playback

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.core.net.toUri
import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.DownloadedPlaybackResolution
import moe.ouom.neriplayer.core.download.DownloadedSongReferenceProbe
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongBuilder
import moe.ouom.neriplayer.core.download.catalog.downloadedSongPlaybackReferenceCandidates
import moe.ouom.neriplayer.core.download.catalog.matchesDownloadedSongCatalogEntry
import moe.ouom.neriplayer.core.download.catalog.resolveDownloadedSongPlaybackReference
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.runtime.resolvePlayableManagedAudioSnapshot
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedPlaybackRequestState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.policy.remoteSourceStableKeyOrNull
import moe.ouom.neriplayer.core.download.policy.resolveDownloadedPlaybackHydrationDelayMs
import moe.ouom.neriplayer.core.download.policy.shouldAllowPendingCatalogPlayback
import moe.ouom.neriplayer.core.download.policy.shouldApplyDownloadedPlaybackHydration
import moe.ouom.neriplayer.core.download.policy.shouldApplyDownloadedPlaybackRequest
import moe.ouom.neriplayer.core.download.policy.shouldEvictMissingDownloadedSongCatalogEntry
import moe.ouom.neriplayer.core.download.policy.toPlaybackSongItem
import moe.ouom.neriplayer.core.download.storage.DOWNLOAD_STAGING_DIR_NAME
import moe.ouom.neriplayer.core.download.storage.PENDING_AUDIO_WRITE_MARKER
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.metadataForAudioEntry
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceLookup
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferenceRegistry
import moe.ouom.neriplayer.core.player.download.playback.AudioDownloadPlaybackCoordinator
import moe.ouom.neriplayer.core.player.download.playback.getLyricsBundleFastImpl
import moe.ouom.neriplayer.core.player.download.playback.isReadableManagedAudioPlaybackAllowed
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedSong

internal const val DOWNLOADED_PLAYBACK_RESOLUTION_ATTEMPTS = 6

internal const val DOWNLOADED_PLAYBACK_RETRY_BASE_DELAY_MS = 50L

internal const val DOWNLOADED_PLAYBACK_RETRY_MAX_DELAY_MS = 250L

internal fun probeDownloadedSongReferences(
    context: Context,
    song: DownloadedSong
): DownloadedSongReferenceProbe {
    var sawMissing = false
    var sawUncertain = false
    for (reference in downloadedSongPlaybackReferenceCandidates(song)) {
        if (reference.contains(DOWNLOAD_STAGING_DIR_NAME, ignoreCase = true)) {
            sawUncertain = true
            continue
        }
        if (!isOptimisticPlaybackCatalogEntryAllowed(
                context = context,
                reference = reference
            )
        ) {
            sawUncertain = true
            continue
        }
        when (ManagedDownloadReferenceLookup.inspect(context, reference)) {
            ManagedDownloadReferenceLookup.Result.Present -> {
                return DownloadedSongReferenceProbe(
                    reference = ManagedDownloadStorage.toPlayableUri(reference) ?: reference,
                    sawMissing = sawMissing,
                    sawUncertain = sawUncertain
                )
            }
            ManagedDownloadReferenceLookup.Result.Missing -> sawMissing = true
            is ManagedDownloadReferenceLookup.Result.PermissionLost,
            is ManagedDownloadReferenceLookup.Result.ProviderFailure,
            ManagedDownloadReferenceLookup.Result.OutOfScope -> sawUncertain = true
        }
    }
    return DownloadedSongReferenceProbe(
        sawMissing = sawMissing,
        sawUncertain = sawUncertain
    )
}

internal fun hydrateDownloadedSidecarLyricsFast(
    context: Context,
    song: SongItem,
    refreshIfMissing: Boolean = false
): SongItem {
    val lyrics = runCatching {
        if (refreshIfMissing) {
            ManagedDownloadStorage.readLyricsBundle(context, song)
        } else {
            getLyricsBundleFastImpl(
                context = context,
                song = song,
                allowColdSafProbe = false
            )
        }
    }.onFailure { error ->
        NPLogger.w(TAG, "下载播放首屏歌词读取失败: ${error.message}", error)
    }.getOrNull() ?: return song
    return song.copy(
        matchedLyric = if (lyrics.hasOriginalSidecar) {
            lyrics.lyric
        } else {
            song.matchedLyric
        },
        matchedTranslatedLyric = if (lyrics.hasTranslatedSidecar) {
            lyrics.translatedLyric
        } else {
            song.matchedTranslatedLyric
        },
        matchedRomanizedLyric = if (lyrics.hasRomanizedSidecar) {
            lyrics.romanizedLyric
        } else {
            song.matchedRomanizedLyric
        }
    )
}

internal fun resolveAudioDuration(context: Context, location: String): Long {
    val uri = when {
        location.startsWith("/") -> Uri.fromFile(File(location))
        else -> location.toUri()
    }
    val quickDuration = runCatching {
        LocalMediaSupport.inspectQuick(context, uri).durationMs
    }.getOrNull()
    if (quickDuration != null && quickDuration > 0L) {
        return quickDuration
    }
    return runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(0L)
                ?: 0L
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrElse { error ->
        NPLogger.w(TAG, "读取下载音频时长失败: ${error.message}", error)
        0L
    }
}

internal fun isOptimisticPlaybackCatalogEntryAllowed(
    context: Context,
    reference: String
): Boolean {
    if (!reference.contains(PENDING_AUDIO_WRITE_MARKER, ignoreCase = true)) {
        return true
    }
    val snapshot = ManagedDownloadStorage.cachedDownloadLibrarySnapshot(
        context = context,
        restorePersisted = false
    ) ?: return shouldAllowPendingCatalogPlayback(
        referenceIsPending = true,
        catalogEntryAvailable = true,
        snapshotAvailable = false
    )
    val audio = snapshot.audioEntriesByLookupKey[reference]
        ?: snapshot.pendingAudioEntries.firstOrNull { entry ->
            entry.reference == reference ||
                entry.mediaUri == reference ||
                entry.localFilePath == reference
        }
        ?: snapshot.audioEntries.firstOrNull { entry ->
            entry.reference == reference || entry.mediaUri == reference
        }
        ?: return shouldAllowPendingCatalogPlayback(
            referenceIsPending = true,
            catalogEntryAvailable = true,
            snapshotAvailable = false
        )
    val metadata = metadataForAudioEntry(snapshot, audio)
    val durableCoreCommitAvailable = isReadableManagedAudioPlaybackAllowed(
        audioIsPending = true,
        downloadActive = false,
        downloadCancelled = false,
        metadata = metadata
    )
    return shouldAllowPendingCatalogPlayback(
        referenceIsPending = true,
        catalogEntryAvailable = true,
        snapshotAvailable = true,
        durableCoreCommitAvailable = durableCoreCommitAvailable
    ) && isReadableManagedAudioPlaybackAllowed(
        audioIsPending = audio.isPendingAudioWrite,
        downloadActive = false,
        downloadCancelled = false,
        metadata = metadata,
        allowLegacyPublishedAudio = !audio.isPendingAudioWrite
    )
}

internal class DownloadCatalogPlayback(
    private val scope: CoroutineScope,
    private val audioOperations: AudioDownloadOperationRegistry,
    private val audioPlayback: () -> AudioDownloadPlaybackCoordinator,
    private val catalogPublication: DownloadCatalogPublication,
    private val completedAudioReferences: AudioDownloadReferenceRegistry,
    private val downloadCancellation: DownloadCancellationState,
    private val downloadedPlayback: DownloadedPlaybackRequestState,
    private val downloadedSongBuilder: DownloadedSongBuilder,
    private val downloadedSongCatalog: DownloadedSongCatalogState,
    private val port: DownloadCatalogPlaybackPort
) {
    internal fun scheduleDownloadedSongReferenceReconcile(
        context: Context,
        song: DownloadedSong,
        probe: DownloadedSongReferenceProbe
    ) {
        if (!probe.sawMissing) return
        val songKey = song.remoteSourceStableKeyOrNull()
            ?: song.stableKey?.trim()?.takeIf(String::isNotBlank)
        val hasActiveDownload = songKey?.let(audioOperations::isSongDownloadActive)
            ?: true
        if (
            shouldEvictMissingDownloadedSongCatalogEntry(
                sawMissing = true,
                sawUncertain = probe.sawUncertain,
                hasActiveDownload = hasActiveDownload
            )
        ) {
            removeMissingDownloadedSongEntry(context, song)
            return
        }
        // 只有所有候选都给出 Missing 证据时才允许强制对账
        catalogPublication.scheduleCatalogReconcile(
            context = context,
            forceRefresh = !probe.sawUncertain
        )
    }

    internal suspend fun resolveDownloadedPlaybackWithRetry(
        context: Context,
        downloadedSong: DownloadedSong,
        sourceSong: SongItem,
        playbackReference: String
    ): DownloadedPlaybackResolution? {
        repeat(DOWNLOADED_PLAYBACK_RESOLUTION_ATTEMPTS) { attemptIndex ->
            val snapshot = ManagedDownloadStorage.cachedDownloadLibrarySnapshot(
                context = context,
                restorePersisted = false
            )
            val cachedAudio = snapshot?.let { currentSnapshot ->
                currentSnapshot.audioEntriesByLookupKey[playbackReference]
                    ?: currentSnapshot.pendingAudioEntries.firstOrNull { entry ->
                        entry.reference == playbackReference ||
                            entry.mediaUri == playbackReference ||
                            entry.localFilePath == playbackReference
                    }
                    ?: ManagedDownloadStorage.findDownloadedAudio(currentSnapshot, sourceSong)
                    ?: ManagedDownloadStorage.findPendingDownloadedAudio(currentSnapshot, sourceSong)
            }
            val verifiedAudio = snapshot?.let { currentSnapshot ->
                cachedAudio?.let { audio ->
                    resolvePlayableManagedAudioSnapshot(
                        context = context,
                        snapshot = currentSnapshot,
                        candidate = audio,
                        song = sourceSong
                    )
                }
            }
            val bridgedAudio = completedAudioReferences.peekCompletedAudioReference(sourceSong)
            val storedAudio = verifiedAudio?.audio ?: cachedAudio ?: bridgedAudio
            val localReference = verifiedAudio?.reference
                ?: audioPlayback().getLocalPlaybackUri(
                    context = context,
                    song = sourceSong
                )
            if (!localReference.isNullOrBlank()) {
                return DownloadedPlaybackResolution(
                    snapshot = verifiedAudio?.snapshot ?: snapshot,
                    audio = storedAudio,
                    reference = localReference
                )
            }

            val directReferenceProbe = probeDownloadedSongReferences(
                context = context,
                song = downloadedSong
            )
            directReferenceProbe.reference?.let { directReference ->
                return DownloadedPlaybackResolution(
                    snapshot = snapshot,
                    audio = storedAudio,
                    reference = directReference
                )
            }
            if (attemptIndex == 0) {
                scheduleDownloadedSongReferenceReconcile(
                    context = context,
                    song = downloadedSong,
                    probe = directReferenceProbe
                )
            }

            if (attemptIndex + 1 < DOWNLOADED_PLAYBACK_RESOLUTION_ATTEMPTS) {
                val retryNumber = attemptIndex + 1
                val delayMs = (DOWNLOADED_PLAYBACK_RETRY_BASE_DELAY_MS * retryNumber)
                    .coerceAtMost(DOWNLOADED_PLAYBACK_RETRY_MAX_DELAY_MS)
                NPLogger.d(
                    TAG,
                    "刚提交音频的本地引用尚未稳定，等待重试: " +
                        "song=${sourceSong.name}, retry=$retryNumber/" +
                        "$DOWNLOADED_PLAYBACK_RESOLUTION_ATTEMPTS, delayMs=$delayMs"
                )
                if (attemptIndex == 0) {
                    catalogPublication.scheduleCatalogReconcile(context, forceRefresh = false)
                }
                delay(delayMs.milliseconds)
                yield()
            }
        }
        return null
    }

    internal fun isLatestDownloadedPlaybackRequest(requestGeneration: Long): Boolean {
        return shouldApplyDownloadedPlaybackRequest(
            requestGeneration = requestGeneration,
            latestGeneration = downloadedPlayback.latestRequestGeneration()
        )
    }

    internal fun scheduleDownloadedPlaybackReferenceValidation(
        context: Context,
        song: DownloadedSong,
        playbackReference: String
    ) {
        scope.launch {
            when (val evidence = ManagedDownloadReferenceLookup.inspect(context, playbackReference)) {
                ManagedDownloadReferenceLookup.Result.Present -> return@launch
                ManagedDownloadReferenceLookup.Result.Missing -> {
                    NPLogger.w(
                        TAG,
                        "下载文件后台校验确认缺失: " +
                            "${song.name}, reference=$playbackReference"
                    )
                    catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
                }
                is ManagedDownloadReferenceLookup.Result.PermissionLost,
                is ManagedDownloadReferenceLookup.Result.ProviderFailure,
                ManagedDownloadReferenceLookup.Result.OutOfScope -> {
                    NPLogger.w(
                        TAG,
                        "下载文件后台校验未取得 Missing 证据，保留目录: " +
                            "${song.name}, reference=$playbackReference, evidence=$evidence"
                    )
                }
            }
        }
    }

    internal fun removeMissingDownloadedSongEntry(
        context: Context,
        song: DownloadedSong
    ) {
        val previousSongs = downloadedSongCatalog.songs.value
        val updatedSongs = previousSongs.filterNot { candidate ->
            matchesDownloadedSongCatalogEntry(candidate, song)
        }
        if (updatedSongs != previousSongs) {
            catalogPublication.publishDownloadedSongs(context, updatedSongs, persistCatalog = true)
            NPLogger.w(
                TAG,
                "移除已确认缺失的下载目录条目: song=${song.name}, " +
                    "reference=${resolveDownloadedSongPlaybackReference(song)}"
            )
        }
        catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
    }

    internal fun playDownloadedSongImpl(context: Context, song: DownloadedSong) {
        val appContext = context.applicationContext
        val requestGeneration = downloadedPlayback.nextRequestGeneration()
        val job = downloadedPlayback.replaceJob {
            scope.launch {
            try {
                if (!isLatestDownloadedPlaybackRequest(requestGeneration)) {
                    return@launch
                }
                val playbackReference = resolveDownloadedSongPlaybackReference(song)
                if (playbackReference.isNullOrBlank()) {
                    NPLogger.w(TAG, "下载文件不存在: ${song.name}, reference=$playbackReference")
                    removeMissingDownloadedSongEntry(appContext, song)
                    return@launch
                }

                val sourceSong = song.toPlaybackSongItem()
                val playbackResolution = resolveDownloadedPlaybackWithRetry(
                    context = appContext,
                    downloadedSong = song,
                    sourceSong = sourceSong,
                    playbackReference = playbackReference
                )
                if (playbackResolution == null) {
                    NPLogger.w(
                        TAG,
                        "播放下载歌曲暂未取得可读本地引用，保留等待收尾: " +
                            "song=${song.name}, reference=$playbackReference"
                    )
                    catalogPublication.scheduleCatalogReconcile(appContext, forceRefresh = false)
                    return@launch
                }
                if (!isLatestDownloadedPlaybackRequest(requestGeneration)) {
                    return@launch
                }
                val storedAudio = playbackResolution.audio
                val playbackUri = playbackResolution.reference
                val playbackSnapshot = playbackResolution.snapshot
                val quickDownloadedSong = storedAudio?.let { audio ->
                    runCatching {
                        downloadedSongBuilder.build(
                            context = appContext,
                            storedAudio = audio,
                            snapshot = playbackSnapshot,
                            existingDownloadTime = song.downloadTime,
                            loadLyricContents = false,
                            resolveLyricFallbacks = false,
                            allowSlowLocalInspection = false
                        )
                    }.logFallback(TAG) { "播放前补全下载歌曲信息失败: file=${audio.name}" }.getOrNull()
                }
                val quickSongBase = (quickDownloadedSong ?: song).toPlaybackSongItem(
                    playbackUri = playbackUri,
                    localFileName = storedAudio?.name
                        ?: ManagedDownloadStorage.normalizeManagedAudioFileName(playbackUri),
                    localFilePath = storedAudio?.localFilePath
                        ?: playbackUri.takeIf { it.startsWith("/") },
                    resolvedDurationMs = song.durationMs
                )
                val quickSong = hydrateDownloadedSidecarLyricsFast(
                    context = appContext,
                    song = quickSongBase
                )
                withContext(Dispatchers.Main.immediate) {
                    if (!isLatestDownloadedPlaybackRequest(requestGeneration)) {
                        return@withContext
                    }
                    DownloadHosts.playback.playPlaylist(listOf(quickSong), 0)
                }

                if (!isLatestDownloadedPlaybackRequest(requestGeneration)) {
                    return@launch
                }
                hydratePlayingDownload(
                    appContext, song, sourceSong, playbackReference, playbackUri, playbackSnapshot,
                    storedAudio, quickDownloadedSong, quickSong, requestGeneration
                )
            } catch (error: CancellationException) {
                // 新的播放请求会取消旧请求，取消不应被记录成播放失败
                return@launch
            } catch (error: Exception) {
                NPLogger.e(TAG, "播放下载文件失败: ${error.message}", error)
            }
            }
        }
        job.invokeOnCompletion {
            downloadedPlayback.clearJobIfCurrent(job)
        }
    }

    private suspend fun hydratePlayingDownload(
        appContext: Context,
        song: DownloadedSong,
        sourceSong: SongItem,
        playbackReference: String,
        playbackUri: String,
        playbackSnapshot: DownloadLibrarySnapshot?,
        storedAudio: StoredEntry?,
        quickDownloadedSong: DownloadedSong?,
        quickSong: SongItem,
        requestGeneration: Long
    ) {
        scheduleDownloadedPlaybackReferenceValidation(appContext, song, playbackReference)
        val refreshedSong = runCatching {
            val hydrationSnapshot: DownloadLibrarySnapshot =
                ManagedDownloadStorage.cachedDownloadLibrarySnapshot(
                context = appContext,
                restorePersisted = false
            )?.let { snapshot ->
                ManagedDownloadStorage.refreshDownloadSidecarSnapshot(
                    context = appContext,
                    snapshot = snapshot
                )
            } ?: playbackSnapshot ?: return@runCatching null
            val hydratedAudio = storedAudio?.let { audio ->
                resolvePlayableManagedAudioSnapshot(
                    context = appContext,
                    snapshot = hydrationSnapshot,
                    candidate = audio,
                    song = sourceSong
                )
            } ?: return@runCatching null
            downloadedSongBuilder.build(
                context = appContext,
                storedAudio = hydratedAudio.audio,
                snapshot = hydratedAudio.snapshot,
                existingDownloadTime = song.downloadTime,
                loadLyricContents = false,
                resolveLyricFallbacks = false,
                allowSlowLocalInspection = false
            )
        }.logFallback(TAG) { "后台补全播放中的下载歌曲信息失败" }.getOrNull() ?: quickDownloadedSong ?: song
        val hydratedDurationMs = refreshedSong.durationMs
            .takeIf { it > 0L }
            ?: quickSong.durationMs.takeIf { it > 0L }
            ?: resolveAudioDuration(appContext, playbackUri)
        val hydratedSong = hydrateDownloadedSidecarLyricsFast(
            context = appContext,
            song = refreshedSong.toPlaybackSongItem(
                playbackUri = playbackUri,
                localFileName = storedAudio?.name
                    ?: ManagedDownloadStorage.normalizeManagedAudioFileName(playbackUri),
                localFilePath = storedAudio?.localFilePath
                    ?: playbackUri.takeIf { it.startsWith("/") },
                resolvedDurationMs = hydratedDurationMs
            ),
            refreshIfMissing = true
        )
        if (hydratedSong != quickSong) {
            delay((resolveDownloadedPlaybackHydrationDelayMs(quickSong, hydratedSong)).milliseconds)
            if (!isLatestDownloadedPlaybackRequest(requestGeneration) ||
                !shouldApplyDownloadedPlaybackHydration(
                    currentSong = DownloadHosts.playback.currentSong,
                    quickSong = quickSong
                )
            ) {
                return
            }
            DownloadHosts.playback.hydrateSongMetadata(
                originalSong = quickSong,
                updatedSong = hydratedSong
            )
        }
    }

    internal fun findAccessibleDownloadedSongPlaybackUriImpl(context: Context, song: SongItem): String? {
        if (downloadCancellation.isCancelled(song.stableKey())) {
            return null
        }
        // core 提交后资产收尾可能尚未刷新 SAF 快照，此时优先使用已发布的
        // 内存目录条目，避免每次播放都触发一次完整 SAF 扫描
        val cachedSong = downloadedSongCatalog.index.find(song)
        if (cachedSong != null) {
            val probe = probeDownloadedSongReferences(
                context = context,
                song = cachedSong
            )
            probe.reference?.let { return it }
            scheduleDownloadedSongReferenceReconcile(
                context = context,
                song = cachedSong,
                probe = probe
            )
            if (probe.sawUncertain) {
                NPLogger.w(
                    TAG,
                    "下载目录缓存候选引用暂不可确认，保留并等待对账: " +
                        "song=${song.name}"
                )
            }
        }

        // 缓存引用失效时才尝试严格快照路径。该路径仍会校验 root 完整性和
        // core metadata，避免把旧目录或临时文件当作可播放音频
        val downloadedSong = port.findFastCachedDownloadedSong(context, song) ?: return null
        val probe = probeDownloadedSongReferences(
            context = context,
            song = downloadedSong
        )
        probe.reference?.let { return it }
        scheduleDownloadedSongReferenceReconcile(
            context = context,
            song = downloadedSong,
            probe = probe
        )
        if (probe.sawUncertain) {
            NPLogger.w(
                TAG,
                "下载快索引候选引用暂不可确认，保留并等待对账: song=${song.name}"
            )
        }
        return null
    }

    internal fun findFastCachedDownloadedSongPlaybackUriImpl(context: Context, song: SongItem): String? {
        val downloadedSong = port.findFastCachedDownloadedSong(context, song) ?: return null
        val probe = probeDownloadedSongReferences(
            context = context,
            song = downloadedSong
        )
        probe.reference?.let { return it }
        scheduleDownloadedSongReferenceReconcile(
            context = context,
            song = downloadedSong,
            probe = probe
        )
        if (probe.sawUncertain) {
            NPLogger.w(
                TAG,
                "下载快索引候选引用暂不可确认，跳过破坏性对账: song=${song.name}"
            )
        }
        return null
    }
}

internal interface DownloadCatalogPlaybackPort {
    fun findFastCachedDownloadedSong(
        context: Context,
        song: SongItem
    ): DownloadedSong?
}
