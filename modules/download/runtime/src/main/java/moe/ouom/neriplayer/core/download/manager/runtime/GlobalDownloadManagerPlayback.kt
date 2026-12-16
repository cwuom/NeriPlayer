package moe.ouom.neriplayer.core.download.manager.runtime

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.DownloadedSongReferenceProbe
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.artifact.*
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongBuilder
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogIndex
import moe.ouom.neriplayer.core.download.catalog.downloadedSongPlaybackReferenceCandidates
import moe.ouom.neriplayer.core.download.catalog.matchesDownloadedSong
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.manager.admission.*
import moe.ouom.neriplayer.core.download.manager.batch.*
import moe.ouom.neriplayer.core.download.manager.catalog.*
import moe.ouom.neriplayer.core.download.manager.catalog.delete.removeManagedDownloadArtifacts
import moe.ouom.neriplayer.core.download.manager.catalog.playback.DownloadCatalogPlayback
import moe.ouom.neriplayer.core.download.manager.commit.inspectFinalizedDownloadedAudio
import moe.ouom.neriplayer.core.download.manager.facade.*
import moe.ouom.neriplayer.core.download.manager.state.*
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.policy.*
import moe.ouom.neriplayer.core.download.policy.buildExpectedDownloadArtists
import moe.ouom.neriplayer.core.download.policy.buildExpectedDownloadTitles
import moe.ouom.neriplayer.core.download.policy.commit.isDurableCoreArtifactState
import moe.ouom.neriplayer.core.download.policy.commit.shouldPreserveAudioForCancellationRollback
import moe.ouom.neriplayer.core.download.policy.expectedDownloadedAudioDurationMs
import moe.ouom.neriplayer.core.download.policy.hasDownloadedAudioDurationMismatch
import moe.ouom.neriplayer.core.download.policy.matchesDownloadedCatalogFileSize
import moe.ouom.neriplayer.core.download.policy.publication.isFinalizedDownloadedMetadata
import moe.ouom.neriplayer.core.download.policy.publication.isUnfinalizedDownloadedMetadata
import moe.ouom.neriplayer.core.download.policy.runNonCancellableDownloadRollback
import moe.ouom.neriplayer.core.download.policy.shouldRepairDownloadedCover
import moe.ouom.neriplayer.core.download.policy.shouldRepairMetadataLessManagedDownload
import moe.ouom.neriplayer.core.download.policy.shouldTrustDirectPresentDownloadedSongReference
import moe.ouom.neriplayer.core.download.policy.shouldTrustFastDownloadedSongCatalogHit
import moe.ouom.neriplayer.core.download.storage.DOWNLOAD_STAGING_DIR_NAME
import moe.ouom.neriplayer.core.download.storage.metadata.ManagedDownloadCoverAssetStore
import moe.ouom.neriplayer.core.download.storage.operation.content.metadataReferenceForAudio
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.metadataForAudioEntry
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceLookup
import moe.ouom.neriplayer.core.player.download.*
import moe.ouom.neriplayer.core.player.download.playback.isReadableManagedAudioPlaybackAllowed
import moe.ouom.neriplayer.core.player.download.sidecar.AudioDownloadSidecars
import moe.ouom.neriplayer.core.player.download.transfer.AudioDownloadTransferPolicy
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.download.ManagedDownloadRestorableMetadata
import moe.ouom.neriplayer.data.model.stableKey

internal fun readDownloadedCatalogReferenceSize(context: Context, reference: String): Long? {
    val observation = ManagedDownloadReferenceLookup.inspectWithSize(context, reference)
    return observation.sizeBytes.takeIf {
        observation.result == ManagedDownloadReferenceLookup.Result.Present
    }
}

internal fun isMetadataOwnedBySong(
    metadata: DownloadedAudioMetadata,
    song: SongItem
): Boolean {
    val identity = song.identity()
    val stableKey = identity.stableKey()
    // 已持久化的身份优先，不能被碰巧相同的数字 id 或空 URI 覆盖
    metadata.stableKey?.trim()?.takeIf(String::isNotBlank)?.let { storedKey ->
        return storedKey == stableKey
    }
    val remoteTrackKey = buildDownloadRemoteTrackKey(
        channelId = metadata.channelId,
        audioId = metadata.audioId,
        subAudioId = metadata.subAudioId
    )
    val songRemoteTrackKey = buildDownloadRemoteTrackKey(
        channelId = song.channelId,
        audioId = song.audioId,
        subAudioId = song.subAudioId
    )
    if (remoteTrackKey != null && songRemoteTrackKey != null) {
        return remoteTrackKey == songRemoteTrackKey
    }
    metadata.identityAlbum?.trim()?.takeIf(String::isNotBlank)?.let { source ->
        if ((metadata.songId ?: 0L) > 0L) {
            return metadata.songId == song.id && source == identity.album
        }
    }
    val storedSongId = metadata.songId
    if (storedSongId != null && storedSongId > 0L && storedSongId == song.id &&
        !metadata.album.isNullOrBlank() &&
        (metadata.album == song.album || metadata.album == identity.album)
    ) {
        return true
    }
    val storedUri = metadata.mediaUri?.trim()?.takeIf(String::isNotBlank) ?: return false
    return storedUri == identity.mediaUri?.trim()?.takeIf(String::isNotBlank)
}

internal fun isRecoveryMetadataOwnedBySong(
    metadata: DownloadedAudioMetadata,
    song: SongItem,
    operationId: String?
): Boolean {
    if (isMetadataOwnedBySong(metadata, song)) return true
    val hasSongIdentity = !metadata.stableKey.isNullOrBlank() ||
        (metadata.songId ?: 0L) > 0L || !metadata.audioId.isNullOrBlank() ||
        !metadata.mediaUri.isNullOrBlank()
    // 无歌曲身份的旧凭据只能用非空 operation 证明归属
    return !hasSongIdentity && !operationId.isNullOrBlank() &&
        metadata.operationId?.trim() == operationId.trim()
}

internal fun buildDownloadRemoteTrackKey(
    channelId: String?,
    audioId: String?,
    subAudioId: String?
): String? {
    val normalizedAudioId = audioId?.takeIf(String::isNotBlank) ?: return null
    return listOfNotNull(
        channelId?.takeIf(String::isNotBlank),
        normalizedAudioId,
        subAudioId?.takeIf(String::isNotBlank)
    ).joinToString("|")
}

internal fun shouldSkipDownload(context: Context, song: SongItem): Boolean {
    if (!LocalSongSupport.isLocalSong(song, context)) {
        return false
    }
    NPLogger.d(TAG, "跳过本地歌曲下载: ${song.name}")
    return true
}

internal suspend fun settleAlreadyDownloadedOperation(
    context: Context,
    song: SongItem,
    operationId: String?,
    expectedAttemptId: Long?,
    reason: String
): Boolean {
    val normalizedOperationId = operationId?.trim()?.takeIf(String::isNotBlank)
        ?: return true
    val songKey = song.stableKey()
    return runCatching {
        var settled = false
        repeat(2) {
            if (!settled) {
                settled = DownloadExecutionRoomStore.markAlreadyDownloadedCompleted(
                    context = context.applicationContext,
                    operationId = normalizedOperationId,
                    stableKey = songKey,
                    expectedAttemptId = expectedAttemptId,
                    errorCode = reason
                )
            }
        }
        settled
    }.onFailure { error ->
        NPLogger.w(
            TAG,
            "已下载 operation 终态收口失败，保留恢复凭据: " +
                "song=${song.name}, operationId=$normalizedOperationId, " +
                "reason=$reason, error=${error.message}",
            error
        )
    }.getOrDefault(false).also { settled ->
        if (settled) {
            NPLogger.d(
                TAG,
                "已下载 operation 已持久完成: " +
                    "song=${song.name}, operationId=$normalizedOperationId, reason=$reason"
            )
        }
    }
}

internal suspend fun resolveManagedRestorableCoverReference(
    context: Context,
    metadata: ManagedDownloadRestorableMetadata,
    baseline: Boolean
): String? = withContext(Dispatchers.IO) {
    resolveRestorableCoverReference(
        metadata = metadata,
        baseline = baseline,
        fingerprintReference = { reference ->
            ManagedDownloadCoverAssetStore.inspect(
                context = context,
                reference = reference
            )
        },
        findManagedReferenceByName = { fileName ->
            ManagedDownloadStorage.findCoverReferenceByFileName(context, fileName)
        },
        findContentAddressedReference = { hash ->
            ManagedDownloadStorage.findCoverReferenceByAssetHash(context, hash)
        }
    )
}

internal class DownloadExistingAudio(
    private val catalogPlayback: DownloadCatalogPlayback,
    private val catalogPublication: DownloadCatalogPublication,
    private val downloadCancellation: DownloadCancellationState,
    private val downloadRuntime: DownloadRuntime,
    private val downloadedAudioMetadataStore: DownloadedAudioMetadataStore,
    private val downloadedSongBuilder: DownloadedSongBuilder,
    private val downloadedSongCatalog: DownloadedSongCatalogState,
    private val audioOperations: AudioDownloadOperationRegistry,
    private val audioSidecars: AudioDownloadSidecars
) {
    internal suspend fun findExistingDownloadedAudio(
        context: Context,
        song: SongItem,
        snapshot: DownloadLibrarySnapshot?,
        allowStorageLookup: Boolean = true
    ): StoredEntry? {
        val songKey = song.stableKey()
        if (downloadCancellation.isCancelled(songKey) || audioOperations.isSongDownloadActive(songKey)) {
            NPLogger.d(
                TAG,
                "跳过已下载检查: song=${song.name}, cancelled=${downloadCancellation.isCancelled(songKey)}, active=${audioOperations.isSongDownloadActive(songKey)}"
            )
            return null
        }
        val existingAudio = ManagedDownloadStorage.peekDownloadedAudio(song)
            ?: snapshot?.let {
                ManagedDownloadStorage.findDownloadedAudioIncludingMetadataLess(it, song)
            }
            ?: if (allowStorageLookup) {
                ManagedDownloadStorage.findDownloadedAudio(context, song)
            } else {
                null
            }
            ?: return null
        NPLogger.d(
            TAG,
            "命中已下载候选文件: song=${song.name}, file=${existingAudio.name}, size=${existingAudio.sizeBytes}"
        )
        return validateExistingDownloadedAudio(
            context = context,
            song = song,
            audio = existingAudio,
            snapshotMetadata = metadataForAudioEntry(
                snapshot = snapshot,
                audio = existingAudio
            )
        )
    }

    internal fun findFastCachedDownloadedSong(
        context: Context,
        song: SongItem,
        catalogIndex: DownloadedSongCatalogIndex = downloadedSongCatalog.index,
        observeReference: (String) -> ManagedDownloadReferenceLookup.Observation? = { reference ->
            ManagedDownloadReferenceLookup.inspectWithSize(context, reference)
        }
    ): DownloadedSong? {
        val downloadedSong = catalogIndex.find(song) ?: return null
        val references = downloadedSongPlaybackReferenceCandidates(downloadedSong)
        if (references.isEmpty()) return null
        val snapshot = ManagedDownloadStorage.cachedDownloadLibrarySnapshot(
            context = context,
            restorePersisted = false
        )
        var sawMissing = false
        var sawUncertain = false
        var sawIncompleteAudio = false
        var sawIndexMismatch = false
        for (reference in references) {
            if (reference.contains(DOWNLOAD_STAGING_DIR_NAME, ignoreCase = true)) {
                sawUncertain = true
                continue
            }
            val observation = observeReference(reference)
            val evidence = observation?.result
            when (evidence) {
                ManagedDownloadReferenceLookup.Result.Present -> Unit
                ManagedDownloadReferenceLookup.Result.Missing -> {
                    sawMissing = true
                    continue
                }
                is ManagedDownloadReferenceLookup.Result.PermissionLost,
                is ManagedDownloadReferenceLookup.Result.ProviderFailure,
                ManagedDownloadReferenceLookup.Result.OutOfScope,
                null -> {
                    sawUncertain = true
                    continue
                }
            }
            val observedSizeBytes = observation.sizeBytes
            if (!matchesDownloadedCatalogFileSize(downloadedSong.fileSize, observedSizeBytes)) {
                sawIncompleteAudio = true
                sawUncertain = true
                continue
            }
            val cachedAudio = snapshot?.let { currentSnapshot ->
                currentSnapshot.audioEntriesByLookupKey[reference]
                    ?: currentSnapshot.pendingAudioEntries.firstOrNull { entry ->
                        entry.reference == reference ||
                            entry.mediaUri == reference ||
                            entry.localFilePath == reference
                    }
                    ?: ManagedDownloadStorage.findPendingDownloadedAudio(currentSnapshot, song)
            }
            if (snapshot == null || !snapshot.rootEntriesComplete) {
                if (
                    shouldTrustDirectPresentDownloadedSongReference(
                        reference = reference,
                        evidence = evidence,
                        snapshot = snapshot,
                        cachedAudio = cachedAudio,
                        recordedSizeBytes = downloadedSong.fileSize,
                        observedSizeBytes = observedSizeBytes
                    )
                ) {
                    NPLogger.d(
                        TAG,
                        "正式下载音频已确认可读，跳过未完成快照门禁: " +
                            "song=${song.name}, reference=$reference, " +
                            "rootEntriesComplete=${snapshot?.rootEntriesComplete}"
                    )
                    catalogPublication.scheduleCatalogReconcile(context, forceRefresh = snapshot != null)
                    return downloadedSong
                }
                sawUncertain = true
                continue
            }
            if (
                cachedAudio != null &&
                !isReadableManagedAudioPlaybackAllowed(
                    audioIsPending = cachedAudio.isPendingAudioWrite,
                    downloadActive = false,
                    downloadCancelled = false,
                    metadata = metadataForAudioEntry(snapshot, cachedAudio),
                    // 非 pending 文件已经由 Present 证据确认可读。旧 v15
                    // 元数据可能只有 downloadFinalized=false 而没有 artifactState,
                    // 不能因为缺少新阶段字段把既有本地歌曲切回远端解析。
                    allowLegacyPublishedAudio = !cachedAudio.isPendingAudioWrite
                )
            ) {
                sawIncompleteAudio = true
                sawUncertain = true
                continue
            }
            if (!shouldTrustFastDownloadedSongCatalogHit(reference, snapshot.knownReferences)) {
                sawIndexMismatch = true
                sawUncertain = true
                continue
            }
            return downloadedSong
        }

        reconcileRejectedFastDownloadedSong(
            context, song, downloadedSong, snapshot, sawIncompleteAudio, sawIndexMismatch, sawMissing, sawUncertain
        )
        return null
    }

    internal suspend fun repairDownloadedCoverIfMissing(
        context: Context,
        song: SongItem,
        downloadedSong: DownloadedSong
    ): DownloadedSong {
        val coverEvidence = downloadedSong.coverPath?.let { reference ->
            ManagedDownloadReferenceLookup.inspect(context, reference)
        }
        if (
            coverEvidence is ManagedDownloadReferenceLookup.Result.PermissionLost ||
            coverEvidence is ManagedDownloadReferenceLookup.Result.ProviderFailure
        ) {
            NPLogger.w(
                TAG,
                "封面引用暂不可确认，跳过替换: song=${song.name}, evidence=$coverEvidence"
            )
            return downloadedSong
        }
        val existingCoverAccessible =
            coverEvidence is ManagedDownloadReferenceLookup.Result.Present
        val hasNetworkCoverCandidate = AudioDownloadTransferPolicy
            .buildCoverDownloadCandidateUrls(song)
            .isNotEmpty()
        if (!shouldRepairDownloadedCover(existingCoverAccessible, hasNetworkCoverCandidate)) {
            return downloadedSong
        }

        val storedAudio = downloadRuntime.resolveStoredAudio(context, song)
            ?: resolveStoredAudio(context, downloadedSong.filePath)
        if (storedAudio == null) {
            NPLogger.w(TAG, "缺少封面但无法定位已下载音频，跳过侧载修复: ${song.name}")
            return downloadedSong
        }

        val sidecarReferences = try {
            audioSidecars.repairCoverForCompletedAudio(
                context = context,
                song = song,
                storedAudio = storedAudio
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(TAG, "已下载歌曲封面侧载修复失败: ${song.name} - ${error.message}", error)
            return downloadedSong
        }
        val repairedCover = sidecarReferences.coverReference
            ?.takeIf { reference ->
                ManagedDownloadReferenceLookup.inspect(context, reference) is
                    ManagedDownloadReferenceLookup.Result.Present
            }
        if (repairedCover == null) {
            NPLogger.w(TAG, "封面侧载修复未生成可访问文件: ${song.name}")
            return downloadedSong
        }

        val metadataPatched = downloadedAudioMetadataStore.persistCoverReference(
            context = context,
            audio = storedAudio,
            coverReference = repairedCover
        )
        val existingMetadata = downloadedAudioMetadataStore.read(context, storedAudio)
        val metadataWritten = metadataPatched || downloadedAudioMetadataStore.persist(
            context = context,
            audio = storedAudio,
            song = song,
            sidecarReferences = sidecarReferences,
            downloadFinalized = isFinalizedDownloadedMetadata(existingMetadata),
            metadataEmbeddingState = existingMetadata?.metadataEmbeddingState,
            resolveExistingSidecars = true
        )
        if (!metadataWritten) {
            NPLogger.w(TAG, "封面侧载已生成但元数据回写失败: ${song.name}")
            catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
        }
        return downloadedSong.copy(coverPath = repairedCover)
    }

    internal suspend fun validateExistingDownloadedAudio(
        context: Context,
        song: SongItem,
        audio: StoredEntry,
        snapshotMetadata: DownloadedAudioMetadata? = null
    ): StoredEntry? {
        // 快照中的长度不是当前存在证据，用户可能已从文件管理器删除音频
        if (ManagedDownloadReferenceLookup.inspect(context, audio.reference) ==
            ManagedDownloadReferenceLookup.Result.Missing
        ) {
            return null
        }
        val metadata = snapshotMetadata ?: run {
            val metadataEntry = ManagedDownloadStorage.findMetadataForAudio(context, audio)
            metadataEntry?.let {
                downloadedAudioMetadataStore.read(
                    context = context,
                    audio = audio,
                    metadataEntry = it
                )
            }
        }
        if (metadata != null && !isMetadataOwnedBySong(metadata, song)) {
            NPLogger.w(TAG, "候选音频身份不匹配，保留文件并拒绝复用: song=${song.name}, file=${audio.name}")
            return null
        }
        if (isUnfinalizedDownloadedMetadata(metadata)) {
            return validateUnfinalizedDownloadedAudio(context, song, audio, metadata ?: return null)
        }

        val hasReadableAudio = audio.sizeBytes > 0L ||
            ManagedDownloadStorage.hasReadableContent(context, audio)
        if (metadata != null && isMetadataOwnedBySong(metadata, song) && hasReadableAudio) {
            NPLogger.d(
                TAG,
                "已下载文件 metadata 快速校验通过: song=${song.name}, file=${audio.name}, size=${audio.sizeBytes}"
            )
            return audio
        }

        val localDetails = downloadedSongBuilder.inspectAudioDetails(context, audio)
        if (metadata != null && localDetails == null) {
            if (hasReadableAudio) {
                NPLogger.w(
                    TAG,
                    "已下载文件存在 metadata 但音频标签不可读，保留并复用: song=${song.name}, file=${audio.name}, size=${audio.sizeBytes}"
                )
                return audio
            }
            NPLogger.w(
                TAG,
                "已下载文件存在 metadata 但文件为空，回滚后重新下载: song=${song.name}, file=${audio.name}, size=${audio.sizeBytes}"
            )
            if (isMetadataOwnedBySong(metadata, song)) {
                rollbackCancelledDownload(context = context, song = song, storedAudio = audio)
            }
            return null
        }
        if (metadata != null && localDetails != null) {
            NPLogger.d(
                TAG,
                "已下载文件校验通过: song=${song.name}, file=${audio.name}, durationMs=${localDetails.durationMs}, size=${audio.sizeBytes}"
            )
            return audio
        }
        if (localDetails == null) {
            // 无法读取音频标签 (常见于 SAF content:// URI)
            // 通过文件名和文件大小判断是否为有效下载
            if (hasReadableAudio && matchesExpectedDownloadFileNameImpl(song, audio)) {
                NPLogger.d(TAG, "无法读取音频标签但文件名匹配，补写元数据: ${audio.name}")
                downloadedAudioMetadataStore.persist(context, audio, song)
                return audio
            }
            NPLogger.w(TAG, "发现无法验证的候选文件，未确认归属前不回滚: song=${song.name}, file=${audio.name}")
            return null
        }

        val shouldRepair = shouldRepairMetadataLessManagedDownload(
            expectedTitles = buildExpectedDownloadTitles(song),
            expectedArtists = buildExpectedDownloadArtists(song),
            expectedDurationMs = song.durationMs.coerceAtLeast(0L),
            actualTitle = localDetails.originalTitle ?: localDetails.title,
            actualArtist = localDetails.originalArtist ?: localDetails.artist,
            actualDurationMs = localDetails.durationMs
        )
        if (!shouldRepair) {
            downloadedAudioMetadataStore.persist(context, audio, song)
            return audio
        }

        NPLogger.w(
            TAG,
            "发现残缺下载文件，回滚后重新下载: song=${song.name}, file=${audio.name}"
        )
        if (matchesExpectedDownloadFileNameImpl(song, audio)) {
            rollbackCancelledDownload(
                context = context,
                song = song,
                storedAudio = audio
            )
        }
        return null
    }

    internal suspend fun cleanupUnfinalizedDownloadForRetry(
        context: Context,
        song: SongItem,
        forceStorageRefresh: Boolean
    ) {
        val audio = ManagedDownloadStorage.findDownloadedAudio(
            context = context,
            song = song,
            forceRefresh = forceStorageRefresh
        ) ?: return
        val metadata = downloadedAudioMetadataStore.read(context, audio)
        if (!isUnfinalizedDownloadedMetadata(metadata)) {
            return
        }
        if (ManagedDownloadStorage.hasReadableContent(context, audio)) {
            NPLogger.d(
                TAG,
                "重试前保留已完整但未最终确认音频，后续只执行收尾: " +
                    "song=${song.name}, file=${audio.name}"
            )
            return
        }
        if (isDurableCoreArtifactState(metadata?.artifactState)) {
            NPLogger.w(
                TAG,
                "core committed 音频暂时不可读，重试清理保留: song=${song.name}, file=${audio.name}"
            )
            return
        }
        val evidence = ManagedDownloadReferenceLookup.inspect(
            context = context,
            reference = audio.reference
        )
        if (!ManagedDownloadReferenceLookup.canMarkMissing(evidence)) {
            NPLogger.w(
                TAG,
                "重试清理缺少 Missing 证据，保留音频: song=${song.name}, evidence=$evidence"
            )
            return
        }
        NPLogger.w(TAG, "重试前清理未最终确认下载文件: song=${song.name}, file=${audio.name}")
        rollbackCancelledDownload(
            context = context,
            song = song,
            storedAudio = audio
        )
    }

    private fun reconcileRejectedFastDownloadedSong(
        context: Context,
        song: SongItem,
        downloadedSong: DownloadedSong,
        snapshot: DownloadLibrarySnapshot?,
        sawIncompleteAudio: Boolean,
        sawIndexMismatch: Boolean,
        sawMissing: Boolean,
        sawUncertain: Boolean
    ) {
        when {
            snapshot == null -> {
                NPLogger.d(
                    TAG,
                    "下载快索引缺少当前目录快照，拒绝把缓存条目视为完成: song=${song.name}"
                )
                catalogPublication.scheduleCatalogReconcile(context, forceRefresh = false)
            }
            !snapshot.rootEntriesComplete -> {
                NPLogger.d(
                    TAG,
                    "下载目录快照不完整，拒绝把缓存条目视为完成: song=${song.name}"
                )
                catalogPublication.scheduleCatalogReconcile(context, forceRefresh = !sawUncertain)
            }
            sawIncompleteAudio -> {
                NPLogger.d(
                    TAG,
                    "下载快索引命中未完成音频，等待 core 或元信息收尾: song=${song.name}"
                )
                catalogPublication.scheduleCatalogReconcile(context, forceRefresh = false)
            }
            sawIndexMismatch -> {
                NPLogger.w(
                    TAG,
                    "下载目录缓存与索引不一致，后台刷新: song=${song.name}"
                )
                catalogPublication.scheduleCatalogReconcile(context, forceRefresh = false)
            }
            sawMissing -> catalogPlayback.scheduleDownloadedSongReferenceReconcile(
                context = context,
                song = downloadedSong,
                probe = DownloadedSongReferenceProbe(
                    sawMissing = true,
                    sawUncertain = sawUncertain
                )
            )
        }
    }

    private suspend fun validateUnfinalizedDownloadedAudio(context: Context, song: SongItem, audio: StoredEntry, metadata: DownloadedAudioMetadata): StoredEntry? {
        val probe = inspectFinalizedDownloadedAudio(context, audio)
        if (probe.readable && hasDownloadedAudioDurationMismatch(
                expectedDownloadedAudioDurationMs(song, metadata), probe.durationMs
            )
        ) {
            NPLogger.w(TAG, "候选音频时长不匹配，保留文件并重新传输: song=${song.name}, file=${audio.name}")
            return null
        }
        if (probe.readable) {
            NPLogger.d(
                TAG,
                "未最终确认音频已通过可读性与时长检查，进入收尾: " +
                    "song=${song.name}, file=${audio.name}"
            )
            return audio
        }
        if (isDurableCoreArtifactState(metadata.artifactState)) {
            NPLogger.w(
                TAG,
                "core committed 音频暂时不可读，禁止验证路径删除: " +
                    "song=${song.name}, file=${audio.name}"
            )
            return audio
        }
        val evidence = ManagedDownloadReferenceLookup.inspect(
            context = context,
            reference = audio.reference
        )
        if (!ManagedDownloadReferenceLookup.canMarkMissing(evidence)) {
            NPLogger.w(
                TAG,
                "未最终确认音频不可读但缺少 Missing 证据，保留: " +
                    "song=${song.name}, file=${audio.name}, evidence=$evidence"
            )
            return audio
        }
        NPLogger.w(TAG, "发现未最终确认且音频不可读，回滚后重新下载: song=${song.name}, file=${audio.name}")
        rollbackCancelledDownload(context = context, song = song, storedAudio = audio)
        return null
    }

    internal suspend fun rollbackCancelledDownload(
        context: Context,
        song: SongItem,
        storedAudio: StoredEntry?,
        sidecarReferences: DownloadedSidecarReferences? = null,
        operationId: String? = null
    ) = runNonCancellableDownloadRollback {
        val appContext = context.applicationContext
        val resolvedStoredAudio = storedAudio ?: downloadRuntime.resolveStoredAudio(appContext, song)
        val resolvedMetadata = resolvedStoredAudio?.let { audio ->
            downloadedAudioMetadataStore.read(appContext, audio)
        }
        if (resolvedStoredAudio != null && shouldPreserveAudioForCancellationRollback(
                audioIsPending = resolvedStoredAudio.isPendingAudioWrite,
                metadataReadable = resolvedMetadata != null,
                downloadFinalized = resolvedMetadata?.downloadFinalized,
                artifactState = resolvedMetadata?.artifactState,
                metadataOperationId = resolvedMetadata?.operationId,
                operationId = operationId
            )
        ) {
            NPLogger.d(
                DOWNLOAD_MANAGER_TAG,
                "跳过无法证明所有权的音频取消回滚: " +
                    "song=${song.name}, state=${resolvedMetadata?.artifactState}, " +
                    "metadataReadable=${resolvedMetadata != null}, operationId=$operationId"
            )
            return@runNonCancellableDownloadRollback
        }
        val candidateBaseNames = buildList {
            resolvedStoredAudio?.nameWithoutExtension
                ?.takeIf(String::isNotBlank)
                ?.let(::add)
            addAll(ManagedDownloadStorage.buildCandidateBaseNames(song))
        }.distinct()
        val directOrphanAudio = if (resolvedStoredAudio == null) {
            ManagedDownloadStorage.findDownloadedAudioByCandidateBaseNames(
                context = appContext,
                candidateBaseNames = candidateBaseNames
            )?.takeUnless { audio ->
                downloadedAudioMetadataStore.read(appContext, audio)?.downloadFinalized == true
            }
        } else {
            null
        }
        val audioForRemoval = resolvedStoredAudio ?: directOrphanAudio
        val explicitReferences = listOfNotNull(
            audioForRemoval?.let(::metadataReferenceForAudio),
            sidecarReferences?.coverReference,
            sidecarReferences?.lyricReference,
            sidecarReferences?.translatedLyricReference,
            sidecarReferences?.romanizedLyricReference
        )

        NPLogger.d(
            DOWNLOAD_MANAGER_TAG,
            "回滚已取消下载: song=${song.name}, audio=${audioForRemoval?.reference}, baseNames=$candidateBaseNames, sidecars=$explicitReferences"
        )

        removeManagedDownloadArtifacts(
            context = appContext,
            songName = song.name,
            storedAudio = audioForRemoval,
            explicitReferences = explicitReferences,
            useCachedSnapshotOnly = false
        )

        val currentSongs = downloadedSongCatalog.songs.value
        val updatedSongs = currentSongs.filterNot { downloaded ->
            (audioForRemoval != null && downloaded.filePath == audioForRemoval.reference) ||
                matchesDownloadedSong(song, downloaded)
        }
        if (updatedSongs != currentSongs) {
            catalogPublication.publishDownloadedSongs(appContext, updatedSongs, persistCatalog = true)
        } else {
            downloadedSongCatalog.bumpPresenceVersion()
        }
        catalogPublication.scheduleCatalogReconcile(appContext, forceRefresh = false)
        NPLogger.d(DOWNLOAD_MANAGER_TAG, "回滚已取消下载完成: ${song.name}")
    }

    /**
     * 从 Managed root 读取恢复基线，避免把当前 Room 或 filesDir 状态当作权威
     */
    internal suspend fun readManagedRestorableMetadata(
        context: Context,
        song: SongItem
    ): ManagedDownloadRestorableMetadata? = withContext(Dispatchers.IO) {
        val storedAudio = downloadRuntime.resolveStoredAudio(context, song)
            ?: ManagedDownloadStorage.findDownloadedAudio(context, song)
            ?: return@withContext null
        val snapshot = ManagedDownloadStorage.cachedDownloadLibrarySnapshot(
            context = context,
            restorePersisted = false
        ) ?: return@withContext null
        resolveFinalizedManagedAudioSnapshot(snapshot, storedAudio)
            ?.metadata
            ?.restorableMetadata
    }
}
