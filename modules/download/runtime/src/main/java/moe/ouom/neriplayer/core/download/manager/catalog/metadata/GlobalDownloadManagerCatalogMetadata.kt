package moe.ouom.neriplayer.core.download.manager.catalog.metadata

import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadedSongMetadataSyncOutcome
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongBuilder
import moe.ouom.neriplayer.core.download.catalog.findDownloadedSongCatalogMatch
import moe.ouom.neriplayer.core.download.catalog.projectDownloadedSongMetadata
import moe.ouom.neriplayer.core.download.catalog.toMetadataPersistenceSong
import moe.ouom.neriplayer.core.download.catalog.upsertDownloadedSongCatalog
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadRuntime
import moe.ouom.neriplayer.core.download.manager.runtime.resolveFinalizedManagedAudioSnapshot
import moe.ouom.neriplayer.core.download.manager.runtime.resolveStoredAudio
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import moe.ouom.neriplayer.core.download.metadata.RestorableMetadataClearPolicy
import moe.ouom.neriplayer.core.download.policy.remoteSourceStableKeyOrNull
import moe.ouom.neriplayer.core.download.policy.runDownloadedSongMetadataSyncSafely
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.DownloadedSong

internal fun buildSongFromDurableMetadata(
    audio: StoredEntry,
    metadata: DownloadedAudioMetadata?
): SongItem? {
    val stableKey = metadata?.stableKey?.takeIf(String::isNotBlank) ?: return null
    return SongItem(
        id = metadata.songId ?: 0L,
        name = metadata.name ?: audio.nameWithoutExtension,
        subtitle = metadata.subtitle,
        artist = metadata.artist ?: "",
        album = metadata.album ?: metadata.identityAlbum ?: "local",
        albumId = 0L,
        durationMs = metadata.durationMs,
        coverUrl = metadata.coverUrl,
        mediaUri = resolveDurableMetadataPlaybackReferenceImpl(audio, metadata),
        matchedLyric = metadata.matchedLyric,
        matchedTranslatedLyric = metadata.matchedTranslatedLyric,
        matchedRomanizedLyric = metadata.matchedRomanizedLyric,
        matchedSongId = metadata.matchedSongId,
        customCoverUrl = metadata.customCoverUrl,
        customName = metadata.customName,
        customArtist = metadata.customArtist,
        originalName = metadata.originalName,
        originalArtist = metadata.originalArtist,
        originalCoverUrl = metadata.originalCoverUrl,
        originalLyric = metadata.originalLyric,
        originalTranslatedLyric = metadata.originalTranslatedLyric,
        originalRomanizedLyric = metadata.originalRomanizedLyric,
        channelId = metadata.channelId,
        audioId = metadata.audioId,
        subAudioId = metadata.subAudioId,
        youtubeContentLabel = metadata.youtubeContentLabel,
        playlistContextId = metadata.playlistContextId,
        sourceStableKey = stableKey,
        localFileName = audio.name,
        localFilePath = audio.localFilePath,
        addedAt = metadata.createdAtMs ?: metadata.downloadTimeMs ?: audio.lastModifiedMs
    )
}

internal fun hasExpectedDownloadedSongMetadata(
    downloadedSong: DownloadedSong,
    song: SongItem
): Boolean {
    return downloadedSong.name == song.name &&
        (song.subtitle == null || downloadedSong.subtitle == song.subtitle) &&
        downloadedSong.artist == song.artist &&
        downloadedSong.album == song.album &&
        downloadedSong.coverUrl == song.coverUrl &&
        downloadedSong.customCoverUrl == song.customCoverUrl &&
        downloadedSong.customName == song.customName &&
        downloadedSong.customArtist == song.customArtist &&
        downloadedSong.originalCoverUrl == song.originalCoverUrl &&
        (song.youtubeContentLabel == null || downloadedSong.youtubeContentLabel == song.youtubeContentLabel) &&
        (
            song.sourceStableKey.isNullOrBlank() ||
                downloadedSong.remoteSourceStableKeyOrNull() == song.sourceStableKey
        )
}

internal fun resolveDurableMetadataPlaybackReferenceImpl(
    audio: StoredEntry,
    metadata: DownloadedAudioMetadata?
): String? {
    return ManagedDownloadStorage.resolveStoredEntryPlaybackUri(audio)
        ?: metadata?.mediaUri
            ?.trim()
            ?.takeIf { reference ->
                reference.startsWith("/") ||
                    reference.startsWith("content:", ignoreCase = true) ||
                    reference.startsWith("file:", ignoreCase = true)
            }
}

internal class DownloadCatalogMetadata(
    private val scope: CoroutineScope,
    private val catalogPublication: DownloadCatalogPublication,
    private val downloadRuntime: DownloadRuntime,
    private val downloadedAudioMetadataStore: DownloadedAudioMetadataStore,
    private val downloadedSongBuilder: DownloadedSongBuilder,
    private val downloadedSongCatalog: DownloadedSongCatalogState,
    private val optimisticCatalogEntry: DownloadOptimisticCatalogEntry
) {
    internal suspend fun publishDownloadedSongMetadataFallback(
        context: Context,
        currentSongs: List<DownloadedSong>,
        catalogSong: DownloadedSong?,
        storedAudio: StoredEntry?,
        song: SongItem,
        reason: String
    ): Boolean {
        val projectedSong = catalogSong
            ?.let { existing -> projectDownloadedSongMetadata(existing, song) }
            ?: storedAudio?.let { audio -> optimisticCatalogEntry.buildOptimisticDownloadedSongImpl(song, audio) }
            ?: return false
        val refreshedSongs = upsertDownloadedSongCatalog(currentSongs, projectedSong)
        catalogPublication.publishDownloadedSongs(context, refreshedSongs, persistCatalog = true)
        downloadedSongCatalog.updateRootKey(ManagedDownloadStorage.currentSnapshotRootKey(context))
        NPLogger.w(
            TAG,
            "下载元数据目录使用已验证标签更新: file=${projectedSong.filePath}, reason=$reason"
        )
        return true
    }

    internal fun syncDownloadedSongMetadataImpl(
        song: SongItem,
        clearRestorableOverrides: RestorableMetadataClearPolicy =
            RestorableMetadataClearPolicy()
    ) {
        scope.launch {
            runDownloadedSongMetadataSyncSafely(
                block = {
                    syncDownloadedSongMetadataNowImpl(song, clearRestorableOverrides)
                },
                onFailure = { error ->
                    NPLogger.e(
                        TAG,
                        "同步下载歌曲元数据后台任务失败: song=${song.name}, " +
                            "error=${error.message}",
                        error
                    )
                }
            )
        }
    }

    /** 模组改过的歌名只用来显示，[labelled] 要换回原来的再写进目录和文件 */
    internal suspend fun syncDownloadedSongMetadataNowImpl(
        labelled: SongItem,
        clearRestorableOverrides: RestorableMetadataClearPolicy =
            RestorableMetadataClearPolicy()
    ): DownloadedSongMetadataSyncOutcome = withContext(Dispatchers.IO) {
        downloadedSongCatalog.metadataSyncMutex.withLock {
            val song = SongLabels.original(labelled)
            val context = DownloadHosts.environment.applicationContext
            val currentSongs = downloadedSongCatalog.songs.value
            val catalogSong = findDownloadedSongCatalogMatch(song, currentSongs)
            val metadataSong = catalogSong
                ?.let { existing -> projectDownloadedSongMetadata(existing, song) }
                ?.toMetadataPersistenceSong(song)
                ?: song
            val resolvedStoredAudio = downloadRuntime.resolveStoredAudio(context, song)
                ?: catalogSong?.let { downloaded ->
                    resolveStoredAudio(context, downloaded.filePath)
                        ?: resolveStoredAudio(context, downloaded.mediaUri)
                }
            if (resolvedStoredAudio == null) {
                if (publishDownloadedSongMetadataFallback(
                        context = context,
                        currentSongs = currentSongs,
                        catalogSong = catalogSong,
                        storedAudio = null,
                        song = metadataSong,
                        reason = "storage entry unavailable"
                    )
                ) {
                    return@withLock DownloadedSongMetadataSyncOutcome.SUCCESS
                }
                NPLogger.w(
                    TAG,
                    "同步下载歌曲元数据失败: file unavailable, song=${song.name}"
                )
                return@withLock DownloadedSongMetadataSyncOutcome.NOT_DOWNLOADED
            }

            val preflightSnapshot = runCatching {
                ManagedDownloadStorage.buildDownloadLibrarySnapshot(
                    context = context,
                    forceRefresh = true
                )
            }.getOrElse { error ->
                NPLogger.w(
                    TAG,
                    "同步下载歌曲元数据前无法确认目录快照，拒绝发布: " +
                        "file=${resolvedStoredAudio.name}, error=${error.message}",
                    error
                )
                catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
                return@withLock DownloadedSongMetadataSyncOutcome.FAILED
            }
            val finalizedStoredAudio = resolveFinalizedManagedAudioSnapshot(
                snapshot = preflightSnapshot,
                candidate = resolvedStoredAudio
            ) ?: run {
                NPLogger.w(
                    TAG,
                    "同步下载歌曲元数据命中未完成或未确认音频，拒绝写回完成状态: " +
                        "file=${resolvedStoredAudio.name}"
                )
                catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
                return@withLock DownloadedSongMetadataSyncOutcome.NOT_DOWNLOADED
            }
            val storedAudio = finalizedStoredAudio.audio

            if (!downloadedAudioMetadataStore.persist(
                    context = context,
                    audio = storedAudio,
                    song = metadataSong,
                    clearRestorableOverrides = clearRestorableOverrides
                )
            ) {
                NPLogger.e(TAG, "同步下载歌曲元数据失败: metadata persist failed, file=${storedAudio.name}")
                if (publishDownloadedSongMetadataFallback(
                        context = context,
                        currentSongs = currentSongs,
                        catalogSong = catalogSong,
                        storedAudio = storedAudio,
                        song = metadataSong,
                        reason = "metadata sidecar persist deferred"
                    )
                ) {
                    return@withLock DownloadedSongMetadataSyncOutcome.SUCCESS
                }
                return@withLock DownloadedSongMetadataSyncOutcome.FAILED
            }

            publishSynchronizedDownloadMetadata(context, currentSongs, catalogSong, storedAudio, metadataSong)
        }
    }

    private suspend fun publishSynchronizedDownloadMetadata(
        context: Context,
        currentSongs: List<DownloadedSong>,
        catalogSong: DownloadedSong?,
        storedAudio: StoredEntry,
        metadataSong: SongItem
    ): DownloadedSongMetadataSyncOutcome {
        downloadedSongCatalog.advanceMetadataRevision()
        val snapshot = ManagedDownloadStorage.cachedDownloadLibrarySnapshot(
            context = context,
            restorePersisted = false
        )?.takeIf { cachedSnapshot ->
            cachedSnapshot.audioEntriesByLookupKey.containsKey(storedAudio.reference) ||
                cachedSnapshot.audioEntriesByLookupKey.containsKey(storedAudio.mediaUri)
        } ?: runCatching {
            ManagedDownloadStorage.buildDownloadLibrarySnapshot(
                context = context,
                forceRefresh = true
            )
        }.getOrElse { error ->
            NPLogger.e(TAG, "同步下载歌曲元数据失败: refresh failed, file=${storedAudio.name}", error)
            if (publishDownloadedSongMetadataFallback(
                    context = context,
                    currentSongs = currentSongs,
                    catalogSong = catalogSong,
                    storedAudio = storedAudio,
                    song = metadataSong,
                    reason = "snapshot refresh failed"
                )
            ) {
                catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
                return DownloadedSongMetadataSyncOutcome.SUCCESS
            }
            return DownloadedSongMetadataSyncOutcome.FAILED
        }
        val refreshedStoredAudio = resolveFinalizedManagedAudioSnapshot(
            snapshot = snapshot,
            candidate = storedAudio
        ) ?: run {
            NPLogger.w(
                TAG,
                "同步下载歌曲元数据后目录快照未提供严格完成凭据，拒绝发布: " +
                    "file=${storedAudio.name}"
            )
            catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
            return DownloadedSongMetadataSyncOutcome.FAILED
        }
        val refreshedSong = runCatching {
            downloadedSongBuilder.build(
                context = context,
                storedAudio = refreshedStoredAudio.audio,
                snapshot = refreshedStoredAudio.snapshot,
                existingDownloadTime = catalogSong?.downloadTime,
                allowSlowLocalInspection = false
            )
        }.getOrElse { error ->
            NPLogger.e(TAG, "同步下载歌曲元数据失败: rebuild failed, file=${storedAudio.name}", error)
            if (publishDownloadedSongMetadataFallback(
                    context = context,
                    currentSongs = currentSongs,
                    catalogSong = catalogSong,
                    storedAudio = storedAudio,
                    song = metadataSong,
                    reason = "catalog rebuild failed"
                )
            ) {
                catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
                return DownloadedSongMetadataSyncOutcome.SUCCESS
            }
            return DownloadedSongMetadataSyncOutcome.FAILED
        }
        if (!hasExpectedDownloadedSongMetadata(refreshedSong, metadataSong)) {
            NPLogger.w(TAG, "下载目录快照未反映最新标签，使用已验证结果: file=${storedAudio.name}")
            publishDownloadedSongMetadataFallback(
                context = context,
                currentSongs = currentSongs,
                catalogSong = catalogSong,
                storedAudio = storedAudio,
                song = metadataSong,
                reason = "catalog metadata stale"
            )
            catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
            return DownloadedSongMetadataSyncOutcome.SUCCESS
        }
        val refreshedSongs = upsertDownloadedSongCatalog(currentSongs, refreshedSong)
        catalogPublication.publishDownloadedSongs(context, refreshedSongs, persistCatalog = true)
        downloadedSongCatalog.updateRootKey(ManagedDownloadStorage.currentSnapshotRootKey(context))
        downloadRuntime.updateFastIndexAfterMetadataEdit(
            context = context,
            song = metadataSong,
            storedAudio = refreshedStoredAudio.audio,
            state = "FINALIZED",
            coverPath = refreshedSong.coverPath
        )
        NPLogger.d(
            TAG,
            "已同步下载歌曲元数据并发布目录: file=${storedAudio.name}, " +
                "customCover=${refreshedSong.customCoverUrl != null}"
        )
        return DownloadedSongMetadataSyncOutcome.SUCCESS
    }
}
