package moe.ouom.neriplayer.core.download.manager.catalog

import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.data.identity.stableKey

import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadArtifactRemovalResult
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadSongDeletePlan
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.catalog.upsertDownloadedSongCatalog
import moe.ouom.neriplayer.core.download.manager.admission.isDownloadClearFenceActive
import moe.ouom.neriplayer.core.download.manager.batch.isFullLibraryDeleteCancellationSettled
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshOutcome
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshPreserveReason
import moe.ouom.neriplayer.core.download.policy.remoteSourceStableKeyOrNull
import moe.ouom.neriplayer.core.download.policy.resolvedLocalFileName
import moe.ouom.neriplayer.core.download.policy.observeDownloadedSongReferencesFromSnapshot
import moe.ouom.neriplayer.core.download.policy.partitionForBoundedParallelism
import moe.ouom.neriplayer.core.download.policy.clear.withDownloadClearRoomTimeout
import moe.ouom.neriplayer.core.download.FastIndexPersistenceRequest
import moe.ouom.neriplayer.core.download.storage.metadata.ManagedMetadataReadUnavailableException
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactState
import moe.ouom.neriplayer.core.download.bootstrap.ManagedLibraryRebuildItem
import moe.ouom.neriplayer.core.download.bootstrap.ManagedLibraryRebuilder
import moe.ouom.neriplayer.core.download.catalog.downloadedSongNewestFirstComparator
import moe.ouom.neriplayer.core.download.catalog.PersistentDownloadedSongDeleteIntentStore
import moe.ouom.neriplayer.core.download.catalog.projectDownloadedSongMetadata
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadFullDeleteBlockReason
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexRebuildToken
import moe.ouom.neriplayer.data.model.download.EmptyScanDecision
import moe.ouom.neriplayer.data.model.download.EmptyScanObservation
import moe.ouom.neriplayer.data.model.download.ScanConfidence
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedDownloadMigrationCheckpointStore
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.common.time.elapsedMillisSince
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.StoredEntry

private const val MAX_AUTOMATIC_EMPTY_CONFIRMATIONS = 2

internal fun GlobalDownloadManager.requestLocalScanLocked(
    context: Context,
    forceRefresh: Boolean
) {
    if (catalogRefresh.refreshJob?.isActive == true) {
        // 同一目录同一时刻只枚举一次。普通刷新直接共享当前结果；只有
        // 当前轮用了缓存而新请求明确要求强刷时，才保留一轮后续枚举
        if (forceRefresh && !catalogRefresh.activeForceRefresh) {
            catalogRefresh.markPendingForceRefresh()
        }
        return
    }

    catalogRefresh.updateActiveForceRefresh(forceRefresh)
    catalogRefresh.attachRefreshJob(scope.launch {
        val processingStateAtStart = ManagedLibraryProcessingCoordinator.state.value
        var latestOutcome: ManagedLibraryRefreshOutcome =
            ManagedLibraryRefreshOutcome.Failed("download directory scan did not run")
        try {
            var nextForceRefresh = forceRefresh
            var automaticEmptyConfirmations = 0
            while (true) {
                latestOutcome = reloadDownloadedSongs(
                    context,
                    forceRefresh = nextForceRefresh
                )
                val preserveReason = (latestOutcome as? ManagedLibraryRefreshOutcome.Preserved)?.reason
                if (nextForceRefresh && automaticEmptyConfirmations < MAX_AUTOMATIC_EMPTY_CONFIRMATIONS &&
                    (preserveReason == ManagedLibraryRefreshPreserveReason.EMPTY_ROOT_CONFIRMATION_PENDING ||
                        preserveReason == ManagedLibraryRefreshPreserveReason.SUSPICIOUS_EMPTY_RESULT)
                ) {
                    // 目录缓存与 catalog 各有空结果确认，只补齐这两层有界确认
                    // Provider 或权限失败不会进入此分支
                    automaticEmptyConfirmations++
                    continue
                }
                nextForceRefresh = consumePendingRefreshRequest() ?: break
            }
            if (latestOutcome is ManagedLibraryRefreshOutcome.Published) {
                DownloadHosts.environment.scheduleQuarantineRecovery(context)
            }
            val retryState = ManagedLibraryProcessingCoordinator.state.value
            val migrationRequestActive = if (
                retryState is ManagedLibraryProcessingState.WaitingForRetry &&
                    retryState.reason == ManagedLibraryProcessingReason.DIRECTORY_CHANGE
            ) {
                runCatching {
                    ManagedDownloadMigrationCheckpointStore(context).readRequest()?.autoResume == true
                }.getOrDefault(true)
            } else {
                false
            }
            val legacyUpgrade = retryState.reason == ManagedLibraryProcessingReason.LEGACY_DATABASE_UPGRADE
            if (shouldCompleteProcessingAfterCatalogPublish(retryState, migrationRequestActive) &&
                (!legacyUpgrade || retryState === processingStateAtStart)
            ) {
                retryState.operationId?.let { operationId ->
                    // 只允许升级完成后开始的扫描收尾，期间重新恢复升级会使旧扫描失效
                    val expectedState = processingStateAtStart.takeIf { legacyUpgrade }
                    if (latestOutcome is ManagedLibraryRefreshOutcome.Published) {
                        ManagedLibraryProcessingCoordinator.complete(context, operationId, expectedState)
                    } else {
                        ManagedLibraryProcessingCoordinator.waitingForRetry(
                            context,
                            operationId,
                            expectedState
                        )
                    }
                }
            }
        } finally {
            val (restartForceRefresh, waiters) = synchronized(this) {
                catalogRefresh.clearRefreshJob()
                catalogRefresh.updateActiveForceRefresh(false)
                if (catalogRefresh.pendingRefresh) {
                    val queuedForceRefresh = catalogRefresh.pendingForceRefresh
                    catalogRefresh.clearPendingRefresh()
                    queuedForceRefresh to emptyList()
                } else {
                    null to catalogRefresh.waitersSnapshot()
                }
            }
            if (restartForceRefresh != null) {
                synchronized(this) {
                    requestLocalScanLocked(context, restartForceRefresh)
                }
            } else {
                waiters.forEach { waiter -> waiter.complete(latestOutcome) }
            }
        }
    })
}

internal suspend fun GlobalDownloadManager.reloadDownloadedSongs(
    context: Context,
    forceRefresh: Boolean = false
): ManagedLibraryRefreshOutcome {
    val scanId = catalogRefresh.nextScanId()
    if (isDownloadClearFenceActive(context)) {
        if (forceRefresh && PersistentDownloadClearFenceStore.activePurpose(context) == DownloadClearPurpose.FULL_LIBRARY_DELETE) {
            return refreshCatalogDuringFullLibraryDelete(context)
        }
        NPLogger.d(TAG, "下载清空栅栏生效，保留现有 catalog 并延后目录扫描")
        return ManagedLibraryRefreshOutcome.Preserved(
            ManagedLibraryRefreshPreserveReason.DOWNLOAD_CLEAR_IN_PROGRESS
        )
    }
    if (isDownloadedSongDeletionActive()) {
        NPLogger.d(TAG, "下载删除进行中，延后目录扫描")
        if (!awaitAllDownloadedSongDeletions()) {
            catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
            return ManagedLibraryRefreshOutcome.Preserved(
                ManagedLibraryRefreshPreserveReason.DOWNLOAD_CLEAR_IN_PROGRESS
            )
        }
        return reloadDownloadedSongs(context, forceRefresh = true)
    }
    catalogRefresh.updateRefreshing(true)
    try {
        val scanStartedAtNs = System.nanoTime()
        val metadataRevisionAtScanStart = downloadedSongCatalog.metadataRevision()
        val catalogRevisionAtScanStart = downloadedSongCatalog.persistenceRevision()
        val fastIndexRebuildToken = runCatching {
            ManagedDownloadStorage.captureFastIndexRebuildToken(context)
        }.onFailure { error ->
            NPLogger.w(TAG, "无法建立 Managed SAF fast index 扫描令牌: ${error.message}")
        }.getOrNull()
        var snapshot = ManagedDownloadStorage.buildDownloadLibrarySnapshot(
            context = context,
            forceRefresh = forceRefresh
        )
        snapshot = ManagedDownloadStorage.refreshDownloadSidecarSnapshot(
            context = context,
            snapshot = snapshot,
            forceRefresh = forceRefresh
        )
        if (isDownloadedSongDeletionActive()) {
            NPLogger.d(TAG, "下载删除进行中，丢弃已完成的目录扫描")
            if (!awaitAllDownloadedSongDeletions()) {
                catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
                return ManagedLibraryRefreshOutcome.Preserved(
                    ManagedLibraryRefreshPreserveReason.DOWNLOAD_CLEAR_IN_PROGRESS
                )
            }
            return reloadDownloadedSongs(context, forceRefresh = true)
        }
        val rebuildPlan = ManagedLibraryRebuilder.plan(snapshot)
        val songs = rebuildDownloadedSongs(
            context = context,
            snapshot = snapshot,
            rebuildPlan = rebuildPlan,
            failureLogPrefix = "解析下载文件失败",
            verifySnapshotReferences = false
        )
        val scanElapsedMs = elapsedMillisSince(scanStartedAtNs)
        val scanMessage =
            "Managed SAF 刷新扫描完成: elapsedMs=$scanElapsedMs, " +
                "root=${snapshot.audioEntries.size}, metadata=${snapshot.metadataByAudioName.size}, " +
                "songs=${songs.size}, sidecarComplete=${snapshot.sidecarEntriesComplete}, " +
                "forceRefresh=$forceRefresh"
        if (scanElapsedMs > DOWNLOAD_LIBRARY_SCAN_TARGET_MS) {
            NPLogger.w(TAG, "$scanMessage, targetMs=$DOWNLOAD_LIBRARY_SCAN_TARGET_MS")
        } else {
            NPLogger.d(TAG, "$scanMessage, targetMs=$DOWNLOAD_LIBRARY_SCAN_TARGET_MS")
        }
        if (fastIndexRebuildToken != null) {
            scheduleFastIndexPersistence(
                snapshot = snapshot,
                rebuildToken = fastIndexRebuildToken
            )
        }
        if (!snapshot.rootEntriesComplete) {
            NPLogger.w(
                TAG,
                "下载目录根项扫描不完整，保留既有 catalog 并等待重扫: " +
                    "observed=${songs.size}, forceRefresh=$forceRefresh"
            )
            if (!forceRefresh) {
                catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
            }
            return ManagedLibraryRefreshOutcome.Preserved(
                if (snapshot.rootEmptyConfirmationPending) {
                    ManagedLibraryRefreshPreserveReason.EMPTY_ROOT_CONFIRMATION_PENDING
                } else {
                    ManagedLibraryRefreshPreserveReason.INCOMPLETE_ROOT_ENUMERATION
                }
            )
        }
        var retryAfterDeletion = false
        var refreshOutcome: ManagedLibraryRefreshOutcome =
            ManagedLibraryRefreshOutcome.Preserved(
                ManagedLibraryRefreshPreserveReason.SUPERSEDED_BY_METADATA_CHANGE
            )
        downloadedSongCatalog.metadataSyncMutex.withLock {
            if (isDownloadedSongDeletionActive()) {
                NPLogger.d(TAG, "下载删除进行中，拒绝发布过期目录扫描")
                retryAfterDeletion = true
                return@withLock
            }
            if (metadataRevisionAtScanStart != downloadedSongCatalog.metadataRevision()) {
                NPLogger.d(TAG, "跳过过期下载目录扫描结果: metadata changed during scan")
                catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
                return@withLock
            }

            val existingSongs = downloadedSongCatalog.songs.value
            // 记录本次扫描的存储根标识，用于和已有 catalog 的根目录比对
            val scanRootKey = ManagedDownloadStorage.currentSnapshotRootKey(context)
            // 同一根目录的扫描突然变空时先保留旧 catalog，因为 DocumentsProvider
            // 可能只返回了空游标或暂时无法列举。换根后的空目录可以直接采用
            // 只有完整扫描确认目录确实为空，或者应用内删除已经发布空结果时才清空旧 catalog
            if (songs.isEmpty() && existingSongs.isNotEmpty()) {
                val storageRootResolvable = ManagedDownloadStorage.isStorageRootResolvable(context)
                val scanMatchesCatalogRoot = downloadedSongCatalog.rootKey == scanRootKey
                val confidence = if (storageRootResolvable) {
                    ScanConfidence.COMPLETE
                } else {
                    ScanConfidence.ROOT_UNAVAILABLE
                }
                // 根目录已经完成一次批量枚举，直接复用快照中的音频引用。
                // 空结果路径不能再对每首歌执行 SAF inspect，否则 1000 首歌曲会
                // 退化为 1000 次 Binder 往返，并且 Provider 瞬时抖动会放大为误判
                val referenceCoverage = observeDownloadedSongReferencesFromSnapshot(
                    existingSongs = existingSongs,
                    snapshot = snapshot
                )
                val emptyDecision = if (scanMatchesCatalogRoot) {
                    managedLibraryReconciler.observeEmpty(
                        observation = EmptyScanObservation(
                            rootKey = scanRootKey,
                            confidence = confidence,
                            isUncached = forceRefresh,
                            knownReferenceCount = referenceCoverage.knownReferenceCount,
                            missingReferenceCount = referenceCoverage.missingReferenceCount,
                            scanId = scanId
                        ),
                        existingCount = existingSongs.size
                    )
                } else {
                    managedLibraryReconciler.reset()
                    EmptyScanDecision.CLEAR_CONFIRMED
                }
                if (
                    scanMatchesCatalogRoot &&
                        emptyDecision != EmptyScanDecision.CLEAR_CONFIRMED
                ) {
                    NPLogger.w(
                        TAG,
                        "扫描结果为空但既有目录非空、存储根可解析且同 root，判定为可疑空结果，保留既有目录: " +
                            "existing=${existingSongs.size}, forceRefresh=$forceRefresh"
                    )
                    // 仅在本次使用了缓存 (非强制刷新) 时安排一次强制重扫尝试恢复
                    // 若本次已是强制刷新仍为空, 则不再重排, 避免瞬时失败演化成无限重扫循环
                    if (!forceRefresh) {
                        catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
                    }
                    refreshOutcome = ManagedLibraryRefreshOutcome.Preserved(
                        ManagedLibraryRefreshPreserveReason.SUSPICIOUS_EMPTY_RESULT
                    )
                    return@withLock
                }
                runCatching {
                    managedDownloadArtifactCoordinator.reconcileEmptyConfirmed(
                        context = context,
                        rootKey = scanRootKey
                    )
                }.onFailure { error ->
                    NPLogger.w(TAG, "确认下载目录为空后清理 artifact 失败: ${error.message}")
                }
            } else if (songs.isNotEmpty()) {
                managedLibraryReconciler.reset()
            }
            runCatching {
                managedDownloadArtifactCoordinator.reconcileCatalog(context, songs)
            }.onFailure { error ->
                NPLogger.w(TAG, "扫描后回填下载 artifact 索引失败: ${error.message}")
            }
            if (existingSongs != songs) {
                if (
                    !catalogPublication.publishScannedDownloadedSongsIfCurrent(
                        context = context,
                        songs = songs,
                        scanRootKey = scanRootKey,
                        expectedCatalogRevision = catalogRevisionAtScanStart,
                        expectedMetadataRevision = metadataRevisionAtScanStart
                    )
                ) {
                    NPLogger.d(
                        TAG,
                        "跳过与 core/catalog 增量发布冲突的下载目录扫描: " +
                            "scanRoot=$scanRootKey"
                    )
                    catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
                    refreshOutcome = ManagedLibraryRefreshOutcome.Preserved(
                        ManagedLibraryRefreshPreserveReason.SUPERSEDED_BY_METADATA_CHANGE
                    )
                    return@withLock
                }
            } else if (!downloadedSongCatalog.ready) {
                synchronized(downloadedSongCatalog.mutationLock) {
                    if (
                        catalogRevisionAtScanStart !=
                            downloadedSongCatalog.persistenceRevision() ||
                            metadataRevisionAtScanStart != downloadedSongCatalog.metadataRevision()
                    ) {
                        NPLogger.d(
                            TAG,
                            "跳过与 core/catalog 增量发布冲突的下载目录就绪标记: " +
                                "scanRoot=$scanRootKey"
                        )
                        catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
                        refreshOutcome = ManagedLibraryRefreshOutcome.Preserved(
                            ManagedLibraryRefreshPreserveReason.SUPERSEDED_BY_METADATA_CHANGE
                        )
                        return@withLock
                    }
                    downloadedSongCatalog.updateIndex(buildDownloadedSongCatalogIndex(songs))
                    downloadedSongCatalog.markReady()
                    downloadedSongCatalog.updateRootKey(scanRootKey)
                }
            }
            refreshOutcome = ManagedLibraryRefreshOutcome.Published(
                rootKey = scanRootKey,
                songCount = songs.size,
                audioFileNames = songs.mapNotNull(DownloadedSong::resolvedLocalFileName).toSet()
            )
        }
        if (retryAfterDeletion) {
            if (!awaitAllDownloadedSongDeletions()) {
                catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
                return ManagedLibraryRefreshOutcome.Preserved(
                    ManagedLibraryRefreshPreserveReason.DOWNLOAD_CLEAR_IN_PROGRESS
                )
            }
            return reloadDownloadedSongs(context, forceRefresh = true)
        }
        return refreshOutcome
    } catch (error: CancellationException) {
        throw error
    } catch (error: ManagedMetadataReadUnavailableException) {
        NPLogger.w(TAG, "下载 metadata 暂不可读，保留现有 catalog: count=${error.references.size}")
        if (!forceRefresh) catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
        return ManagedLibraryRefreshOutcome.Preserved(ManagedLibraryRefreshPreserveReason.INCOMPLETE_METADATA_READ)
    } catch (error: Exception) {
        NPLogger.e(TAG, "扫描已下载文件失败: ${error.message}", error)
        return ManagedLibraryRefreshOutcome.Failed(
            error.message?.takeIf(String::isNotBlank)
                ?: error::class.java.simpleName
        )
    } finally {
        catalogRefresh.updateRefreshing(false)
    }
}

private suspend fun GlobalDownloadManager.refreshCatalogDuringFullLibraryDelete(
    context: Context
): ManagedLibraryRefreshOutcome {
    val preserved = ManagedLibraryRefreshOutcome.Preserved(
        ManagedLibraryRefreshPreserveReason.DOWNLOAD_CLEAR_IN_PROGRESS
    )
    // 后台删除回放没有界面删除会话，必须与它共用物理删除锁
    if (!downloadedSongDeletes.mutex.tryLock()) return preserved
    catalogRefresh.updateRefreshing(true)
    try {
        if (isDownloadedSongDeletionActive()) return preserved
        val lease = ManagedDownloadDirectoryMutationFence.acquireDeleteLeaseOrNull(context)
            ?: return preserved
        lease.use {
            val intent = PersistentDownloadedSongDeleteIntentStore.read(context)
                ?: return preserved
            val rootKey = ManagedDownloadStorage.currentSnapshotCacheKey(context)
            if (intent.rootKey != rootKey || !isFullLibraryDeleteCancellationSettled(context)) {
                return preserved
            }
            val fenceEpoch = PersistentDownloadClearFenceStore.currentEpoch(context)
            val (existingSongs, catalogRevision, metadataRevision) = synchronized(downloadedSongCatalog.mutationLock) {
                if (downloadedSongCatalog.rootKey != rootKey) return preserved
                Triple(
                    downloadedSongCatalog.songs.value,
                    downloadedSongCatalog.persistenceRevision(),
                    downloadedSongCatalog.metadataRevision()
                )
            }
            // 未决侧载不代表音频仍存在，但不完整枚举或不可读 receipt 仍需保留
            val plan = ManagedDownloadStorage.buildFullLibraryDeletePlan(context, existingSongs)
            val blockingReasons = plan.blockingReasonCounts
            if (ManagedDownloadFullDeleteBlockReason.INCOMPLETE_ENUMERATION in blockingReasons ||
                ManagedDownloadFullDeleteBlockReason.ROOT_CHANGED in blockingReasons
            ) {
                return ManagedLibraryRefreshOutcome.Preserved(
                    if (plan.rootEmptyConfirmationPending) {
                        ManagedLibraryRefreshPreserveReason.EMPTY_ROOT_CONFIRMATION_PENDING
                    } else {
                        ManagedLibraryRefreshPreserveReason.INCOMPLETE_ROOT_ENUMERATION
                    }
                )
            }
            if (ManagedDownloadFullDeleteBlockReason.METADATA_UNAVAILABLE in blockingReasons) {
                return ManagedLibraryRefreshOutcome.Preserved(
                    ManagedLibraryRefreshPreserveReason.INCOMPLETE_METADATA_READ
                )
            }
            val missingSongs = findConfirmedMissingDownloadedSongs(context, existingSongs).toHashSet()
            val visibleSongs = existingSongs.filterNot(missingSongs::contains)
            return downloadedSongCatalog.metadataSyncMutex.withLock {
                if (!isFullLibraryDeleteCancellationSettled(context)) return@withLock preserved
                val currentIntent = PersistentDownloadedSongDeleteIntentStore.read(context)
                synchronized(downloadedSongCatalog.mutationLock) {
                    if (isDownloadedSongDeletionActive() ||
                        PersistentDownloadClearFenceStore.currentEpoch(context) != fenceEpoch ||
                        currentIntent == null ||
                        currentIntent.requestedAtMs != intent.requestedAtMs ||
                        currentIntent.rootKey != rootKey ||
                        ManagedDownloadStorage.currentSnapshotCacheKey(context) != rootKey ||
                        downloadedSongCatalog.rootKey != rootKey ||
                        downloadedSongCatalog.persistenceRevision() != catalogRevision ||
                        downloadedSongCatalog.metadataRevision() != metadataRevision
                    ) {
                        return@synchronized ManagedLibraryRefreshOutcome.Preserved(
                            ManagedLibraryRefreshPreserveReason.SUPERSEDED_BY_METADATA_CHANGE
                        )
                    }
                    if (visibleSongs != existingSongs) {
                        // 这里只更新可见目录，未决 core 的 Room 恢复材料和删除意图继续保留
                        catalogPublication.publishDownloadedSongs(context, visibleSongs, persistCatalog = true)
                    }
                    NPLogger.d(
                        TAG,
                        "全选删除待收敛时强制刷新目录: previous=${existingSongs.size}, " +
                            "missing=${missingSongs.size}, visible=${visibleSongs.size}"
                    )
                    ManagedLibraryRefreshOutcome.Published(
                        rootKey = rootKey,
                        songCount = visibleSongs.size,
                        audioFileNames = visibleSongs
                            .mapNotNull(DownloadedSong::resolvedLocalFileName)
                            .toSet()
                    )
                }
            }
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: ManagedMetadataReadUnavailableException) {
        NPLogger.w(TAG, "删除待收敛时 metadata 暂不可读，保留目录: count=${error.references.size}")
        return ManagedLibraryRefreshOutcome.Preserved(ManagedLibraryRefreshPreserveReason.INCOMPLETE_METADATA_READ)
    } catch (error: Exception) {
        NPLogger.w(TAG, "删除待收敛时刷新未能确认物理目录，保留现有 catalog: ${error.message}")
        return ManagedLibraryRefreshOutcome.Failed(error.message ?: error::class.java.simpleName)
    } finally {
        catalogRefresh.updateRefreshing(false)
        downloadedSongDeletes.mutex.unlock()
    }
}

internal fun GlobalDownloadManager.buildSongFromDurableMetadata(
    audio: StoredEntry,
    metadata: DownloadedAudioMetadata?
): SongItem? {
    val stableKey = metadata?.stableKey?.takeIf(String::isNotBlank) ?: return null
    return SongItem(
        id = metadata.songId ?: 0L,
        name = metadata.name ?: audio.nameWithoutExtension,
        artist = metadata.artist ?: "",
        album = metadata.album ?: metadata.identityAlbum ?: "local",
        albumId = 0L,
        durationMs = metadata.durationMs,
        coverUrl = metadata.coverUrl,
        mediaUri = resolveDurableMetadataPlaybackReference(audio, metadata),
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

internal suspend fun GlobalDownloadManager.publishDownloadedSongMetadataFallback(
    context: Context,
    currentSongs: List<DownloadedSong>,
    catalogSong: DownloadedSong?,
    storedAudio: StoredEntry?,
    song: SongItem,
    reason: String
): Boolean {
    val projectedSong = catalogSong
        ?.let { existing -> projectDownloadedSongMetadata(existing, song) }
        ?: storedAudio?.let { audio -> buildOptimisticDownloadedSong(song, audio) }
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

internal fun GlobalDownloadManager.hasExpectedDownloadedSongMetadata(
    downloadedSong: DownloadedSong,
    song: SongItem
): Boolean {
    return downloadedSong.name == song.name &&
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

internal fun GlobalDownloadManager.scheduleFastIndexPersistence(
    snapshot: DownloadLibrarySnapshot,
    rebuildToken: ManagedLibraryFastIndexRebuildToken
) {
    val request = FastIndexPersistenceRequest(
        snapshot = snapshot,
        rebuildToken = rebuildToken
    )
    synchronized(catalogPersistence.fastIndexLock) {
        catalogPersistence.offerFastIndexRequest(request)
        if (catalogPersistence.fastIndexJob?.isActive == true) {
            return
        }
        val job = scope.launch {
            while (true) {
                val nextRequest = synchronized(catalogPersistence.fastIndexLock) {
                    catalogPersistence.takeFastIndexRequest()
                } ?: break
                try {
                    val appContext = DownloadHosts.environment.applicationContext
                    if (isDownloadClearFenceActive(appContext)) {
                        continue
                    }
                    val persisted = ManagedDownloadStorage.persistFastIndex(
                        context = appContext,
                        snapshot = nextRequest.snapshot,
                        rebuildToken = nextRequest.rebuildToken
                    )
                    if (!persisted) {
                        NPLogger.d(
                            TAG,
                            "扫描期间 fast index 已有增量变更，跳过过期全量写入"
                        )
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    NPLogger.w(TAG, "写入 Managed SAF fast index 失败: ${error.message}")
                }
            }
        }
        catalogPersistence.attachFastIndexJob(job)
        job.invokeOnCompletion {
            synchronized(catalogPersistence.fastIndexLock) {
                catalogPersistence.releaseFastIndexJob(job)
            }
        }
    }
}

internal suspend fun GlobalDownloadManager.rebuildDownloadedSongs(
    context: Context,
    snapshot: DownloadLibrarySnapshot,
    rebuildPlan: List<ManagedLibraryRebuildItem>,
    failureLogPrefix: String,
    verifySnapshotReferences: Boolean
): List<DownloadedSong> {
    val songs = ArrayList<DownloadedSong>(rebuildPlan.size)
    partitionForBoundedParallelism(
        items = rebuildPlan,
        maxParallelism = DOWNLOADED_SONG_BUILD_PARALLELISM
    ).forEach { batch ->
        val builtBatch = coroutineScope {
            batch.map { rebuildItem ->
                async(downloadedSongBuildDispatcher) {
                    try {
                        buildDownloadedSong(
                            context = context,
                            storedAudio = rebuildItem.audio,
                            snapshot = snapshot,
                            existingDownloadTime = rebuildItem.logicalTimeMs,
                            loadLyricContents = false,
                            resolveLyricFallbacks = false,
                            allowSlowLocalInspection = false,
                            verifySnapshotReferences = verifySnapshotReferences
                        )
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        NPLogger.w(
                            TAG,
                            "$failureLogPrefix: ${rebuildItem.audio.name} - ${error.message}"
                        )
                        null
                    }
                }
            }.awaitAll()
        }
        builtBatch.filterNotNullTo(songs)
    }
    return songs.sortedWith(downloadedSongNewestFirstComparator)
}

internal suspend fun GlobalDownloadManager.markDownloadArtifactFinalized(
    context: Context,
    song: SongItem,
    storedAudio: StoredEntry,
    leaseId: String?
): Boolean {
    return runCatching {
        managedDownloadArtifactCoordinator.markFinalized(
            context = context,
            song = song,
            storedAudio = storedAudio,
            expectedLeaseId = leaseId
        )
    }.onFailure { error ->
        NPLogger.w(TAG, "写入下载 artifact 完成状态失败: ${error.message}")
    }.getOrNull()?.isApplied == true
}

internal suspend fun GlobalDownloadManager.markDownloadArtifactRetryable(
    context: Context,
    song: SongItem,
    leaseId: String?,
    errorCode: String
) {
    runCatching {
        managedDownloadArtifactCoordinator.markRetryable(
            context = context,
            song = song,
            expectedLeaseId = leaseId,
            errorCode = errorCode
        )
    }.onFailure { error ->
        NPLogger.w(TAG, "写入下载 artifact 重试状态失败: ${error.message}")
    }
}

internal suspend fun GlobalDownloadManager.markDownloadArtifactWaitingForStorage(
    context: Context,
    song: SongItem,
    leaseId: String?,
    errorCode: String
) {
    try {
        managedDownloadArtifactCoordinator.markWaitingForStorage(
            context = context,
            song = song,
            expectedLeaseId = leaseId,
            errorCode = errorCode
        )
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        NPLogger.w(TAG, "写入下载 artifact 空间等待状态失败: ${error.message}")
    }
}

internal suspend fun GlobalDownloadManager.markDownloadArtifactRepairRequired(
    context: Context,
    song: SongItem,
    leaseId: String?,
    errorCode: String
) {
    runCatching {
        managedDownloadArtifactCoordinator.markRepairRequired(
            context = context,
            song = song,
            expectedLeaseId = leaseId,
            errorCode = errorCode
        )
    }.onFailure { error ->
        NPLogger.w(TAG, "写入下载 artifact 修复状态失败: ${error.message}")
    }
}

internal suspend fun GlobalDownloadManager.markDownloadArtifactMissingConfirmed(
    context: Context,
    song: SongItem,
    errorCode: String?
) {
    runCatching {
        managedDownloadArtifactCoordinator.markMissingConfirmed(
            context = context,
            song = song,
            errorCode = errorCode
        )
    }.onFailure { error ->
        NPLogger.w(TAG, "写入下载 artifact 缺失确认状态失败: ${error.message}")
    }
}

internal fun GlobalDownloadManager.handOffDownloadArtifactLeaseToTaskClear(
    context: Context,
    songKey: String,
    operationId: String?,
    expectedLeaseId: String
): Boolean {
    if (
        !PersistentDownloadClearFenceStore.hasPersistedFence(context) ||
            !PersistentDownloadClearFenceStore.isTaskProgressActive(context) ||
            !PersistentDownloadClearFenceStore.isBlocked(
                context = context,
                stableKey = songKey,
                operationId = operationId
            )
    ) {
        return false
    }
    executionState.releaseArtifactLease(songKey, expectedLeaseId)
    return true
}

internal suspend fun GlobalDownloadManager.releaseDownloadArtifactClaim(
    context: Context,
    song: SongItem,
    expectedLeaseId: String
) {
    val songKey = song.stableKey()
    executionState.releaseArtifactLease(songKey, expectedLeaseId)
    suspend fun persistCancellation() {
        val settled = managedDownloadArtifactCoordinator.settleLeaseAnyRoot(
            context = context,
            song = song,
            expectedLeaseId = expectedLeaseId,
            requestedState = ManagedDownloadArtifactState.CANCELLED,
            errorCode = "USER_CANCELLED"
        )
        if (!settled) {
            NPLogger.d(
                TAG,
                "取消时未找到匹配 artifact lease，保留当前根对账: " +
                    "song=$songKey"
            )
        }
    }
    try {
        if (PersistentDownloadClearFenceStore.isActive(context)) {
            // 清空期间取消回调也要把 artifact 状态落盘，避免重启后重新出现旧任务
            withContext(NonCancellable) {
                persistCancellation()
            }
        } else {
            persistCancellation()
        }
    } catch (error: CancellationException) {
        if (!PersistentDownloadClearFenceStore.isActive(context)) {
            throw error
        }
        // 栅栏刚在 Provider 调用期间生效时，补一次不可取消的持久化
        try {
            withContext(NonCancellable) {
                persistCancellation()
            }
        } catch (retryError: CancellationException) {
            NPLogger.w(
                TAG,
                "清空期间 artifact 取消状态未确认，保留恢复凭据: " +
                    "song=$songKey, error=${retryError.message}",
                retryError
            )
        } catch (retryError: Exception) {
            NPLogger.w(
                TAG,
                "清空期间 artifact 取消状态未确认，保留恢复凭据: " +
                    "song=$songKey, error=${retryError.message}",
                retryError
            )
        }
    } catch (error: Exception) {
        NPLogger.w(TAG, "释放下载 artifact lease 失败: ${error.message}")
    }
}

internal suspend fun GlobalDownloadManager.releaseDownloadArtifactAfterExecutionOwnershipLoss(
    context: Context,
    song: SongItem,
    operationId: String,
    expectedLeaseId: String,
    boundedRoomWait: Boolean = false
) {
    if (
        !boundedRoomWait &&
            handOffDownloadArtifactLeaseToTaskClear(
                context = context,
                songKey = song.stableKey(),
                operationId = operationId,
                expectedLeaseId = expectedLeaseId
            )
    ) {
        return
    }
    val operationState = if (boundedRoomWait) {
        withDownloadClearRoomTimeout(
            operation = "read artifact ownership operation state"
        ) {
            DownloadExecutionRoomStore.state(context, operationId)
        }
    } else {
        DownloadExecutionRoomStore.state(context, operationId)
    }
    val stoppedByUser = if (boundedRoomWait) {
        withDownloadClearRoomTimeout(
            operation = "read artifact ownership stop marker"
        ) {
            DownloadExecutionRoomStore.isStopped(context, operationId)
        }
    } else {
        DownloadExecutionRoomStore.isStopped(context, operationId)
    }
    val preserveForResume = operationState == "RETRYABLE" || stoppedByUser
    if (preserveForResume) {
        markDownloadArtifactRetryable(
            context = context,
            song = song,
            leaseId = expectedLeaseId,
            errorCode = "EXECUTION_OWNERSHIP_LOST"
        )
        executionState.releaseArtifactLease(song.stableKey(), expectedLeaseId)
    } else {
        releaseDownloadArtifactClaim(context, song, expectedLeaseId)
    }
}

internal suspend fun GlobalDownloadManager.removeManagedDownloadArtifacts(
    context: Context,
    songName: String,
    storedAudio: StoredEntry?,
    explicitReferences: List<String> = emptyList(),
    useCachedSnapshotOnly: Boolean = false
): ManagedDownloadArtifactRemovalResult {
    return ManagedDownloadStorage.removeArtifacts(
        context = context,
        songName = songName,
        storedAudio = storedAudio,
        explicitReferences = explicitReferences,
        useCachedSnapshotOnly = useCachedSnapshotOnly,
        logger = { message -> NPLogger.d(TAG, message) }
    )
}

internal suspend fun GlobalDownloadManager.buildManagedDownloadDeletePlans(
    context: Context,
    songs: List<DownloadedSong>
): List<ManagedDownloadSongDeletePlan> {
    return ManagedDownloadStorage.buildDeletePlans(context, songs)
}
