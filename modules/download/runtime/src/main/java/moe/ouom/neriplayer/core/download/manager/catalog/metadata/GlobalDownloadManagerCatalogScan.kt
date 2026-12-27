package moe.ouom.neriplayer.core.download.manager.catalog.metadata

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.common.time.elapsedMillisSince
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.FastIndexPersistenceRequest
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.bootstrap.ManagedLibraryRebuildItem
import moe.ouom.neriplayer.core.download.bootstrap.ManagedLibraryRebuilder
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongBuilder
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogStore
import moe.ouom.neriplayer.core.download.catalog.PersistentDownloadedSongDeleteIntentStore
import moe.ouom.neriplayer.core.download.catalog.buildDownloadedSongCatalogIndex
import moe.ouom.neriplayer.core.download.catalog.downloadedSongNewestFirstComparator
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadFullDeleteBlockReason
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexRebuildToken
import moe.ouom.neriplayer.core.download.manager.admission.isDownloadClearFenceActive
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.filterMissingDeleteRecoveryPreview
import moe.ouom.neriplayer.core.download.manager.catalog.findConfirmedMissingDownloadedSongs
import moe.ouom.neriplayer.core.download.manager.state.DownloadCatalogPersistenceState
import moe.ouom.neriplayer.core.download.manager.state.DownloadCatalogRefreshState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongDeleteState
import moe.ouom.neriplayer.core.download.policy.observeDownloadedSongReferencesFromSnapshot
import moe.ouom.neriplayer.core.download.policy.partitionForBoundedParallelism
import moe.ouom.neriplayer.core.download.policy.resolvedLocalFileName
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.core.download.reconcile.ManagedLibraryReconciler
import moe.ouom.neriplayer.core.download.storage.metadata.ManagedMetadataReadUnavailableException
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedDownloadMigrationCheckpointStore
import moe.ouom.neriplayer.data.local.storage.LocalStorageRootGeneration
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.download.EmptyScanDecision
import moe.ouom.neriplayer.data.model.download.EmptyScanObservation
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingPhase
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshOutcome
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshPreserveReason
import moe.ouom.neriplayer.data.model.download.ScanConfidence
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose

private const val MAX_AUTOMATIC_EMPTY_CONFIRMATIONS = 2

internal const val DOWNLOADED_SONG_BUILD_PARALLELISM = 4

internal const val DOWNLOAD_LIBRARY_SCAN_TARGET_MS = 3_000L

internal class DownloadCatalogScan(
    private val scope: CoroutineScope,
    private val catalogPersistence: DownloadCatalogPersistenceState<FastIndexPersistenceRequest>,
    private val catalogPublication: DownloadCatalogPublication,
    private val catalogRefresh: DownloadCatalogRefreshState,
    private val downloadedSongBuildDispatcher: CoroutineDispatcher,
    private val downloadedSongBuilder: DownloadedSongBuilder,
    private val downloadedSongCatalog: DownloadedSongCatalogState,
    private val downloadedSongCatalogStore: DownloadedSongCatalogStore,
    private val downloadedSongDeletes: DownloadedSongDeleteState,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val managedLibraryReconciler: ManagedLibraryReconciler,
    private val port: DownloadCatalogScanPort
) {
    internal fun requestLocalScanLocked(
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
                    val folderGeneration = LocalStorageRootGeneration.current()
                    latestOutcome = reloadDownloadedSongs(
                        context,
                        forceRefresh = nextForceRefresh
                    )
                    // 每轮发布都要通知，后面排队的强刷可能失败
                    (latestOutcome as? ManagedLibraryRefreshOutcome.Published)?.let { published ->
                        port.schedulePostponedArtifactRecovery(context, published.rootKey)
                    }
                    val preserveReason = (latestOutcome as? ManagedLibraryRefreshOutcome.Preserved)?.reason
                    if (latestOutcome.interruptsEmptyScans()) managedLibraryReconciler.reset()
                    if (nextForceRefresh && automaticEmptyConfirmations < MAX_AUTOMATIC_EMPTY_CONFIRMATIONS &&
                        (preserveReason == ManagedLibraryRefreshPreserveReason.EMPTY_ROOT_CONFIRMATION_PENDING ||
                            preserveReason == ManagedLibraryRefreshPreserveReason.SUSPICIOUS_EMPTY_RESULT)
                    ) {
                        // 目录缓存与 catalog 各有空结果确认，只补齐这两层有界确认
                        // Provider 或权限失败不会进入此分支
                        automaticEmptyConfirmations++
                        continue
                    }
                    nextForceRefresh = consumePendingRefreshRequest(folderGeneration) ?: break
                    automaticEmptyConfirmations = 0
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
                    }.logFallback(TAG) { "读取迁移请求失败，按仍在迁移处理" }.getOrDefault(true)
                } else {
                    false
                }
                val legacyUpgrade = retryState.reason == ManagedLibraryProcessingReason.LEGACY_DATABASE_UPGRADE
                if (shouldCompleteProcessingAfterCatalogPublishImpl(retryState, migrationRequestActive) &&
                    (!legacyUpgrade || retryState === processingStateAtStart)
                ) {
                    retryState.operationId?.let { operationId ->
                        // 只允许升级完成后开始的扫描收尾，期间重新恢复升级会使旧扫描失效
                        val expectedState = processingStateAtStart.takeIf { legacyUpgrade }
                        when {
                            latestOutcome !is ManagedLibraryRefreshOutcome.Published ->
                                ManagedLibraryProcessingCoordinator.waitingForRetry(context, operationId, expectedState)
                            legacyUpgrade ->
                                ManagedLibraryProcessingCoordinator.complete(context, operationId, expectedState)
                            else -> port.endDirectoryChange(context, operationId)
                        }
                    }
                }
            } finally {
                val (restartForceRefresh, waiters) = port.withCatalogRefreshMonitor {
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
                    port.withCatalogRefreshMonitor {
                        requestLocalScanLocked(context, restartForceRefresh)
                    }
                } else {
                    waiters.forEach { waiter -> waiter.complete(latestOutcome) }
                }
            }
        })
    }

    internal suspend fun reloadDownloadedSongs(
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
        if (port.isDownloadedSongDeletionActive()) {
            NPLogger.d(TAG, "下载删除进行中，延后目录扫描")
            if (!port.awaitAllDownloadedSongDeletions()) {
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
            val folder = ScannedFolder.current(context)
            val metadataRevisionAtScanStart = downloadedSongCatalog.metadataRevision()
            val catalogRevisionAtScanStart = downloadedSongCatalog.persistenceRevision()
            val fastIndexRebuildToken = runCatching {
                ManagedDownloadStorage.captureFastIndexRebuildToken(context)
            }.onFailure { error ->
                NPLogger.w(TAG, "无法建立 Managed SAF fast index 扫描令牌: ${error.message}", error)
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
            if (port.isDownloadedSongDeletionActive()) {
                NPLogger.d(TAG, "下载删除进行中，丢弃已完成的目录扫描")
                if (!port.awaitAllDownloadedSongDeletions()) {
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
            preserveIncompleteCatalogScan(context, snapshot, songs.size, forceRefresh)?.let { return it }
            val refreshOutcome = downloadedSongCatalog.metadataSyncMutex.withLock {
                publishReloadedCatalogLocked(
                    context, folder, snapshot, songs, forceRefresh, scanId,
                    metadataRevisionAtScanStart, catalogRevisionAtScanStart
                )
            }
            if (refreshOutcome == null) {
                if (!port.awaitAllDownloadedSongDeletions()) {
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

    private fun preserveIncompleteCatalogScan(
        context: Context,
        snapshot: DownloadLibrarySnapshot,
        songCount: Int,
        forceRefresh: Boolean
    ): ManagedLibraryRefreshOutcome.Preserved? {
        if (!snapshot.rootEntriesComplete) {
            NPLogger.w(
                TAG,
                "下载目录根项扫描不完整，保留既有 catalog 并等待重扫: " +
                    "observed=$songCount, forceRefresh=$forceRefresh"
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
        return null
    }

    private suspend fun confirmEmptyScannedCatalog(
        context: Context,
        snapshot: DownloadLibrarySnapshot,
        songs: List<DownloadedSong>,
        existingSongs: List<DownloadedSong>,
        scanRootKey: String,
        forceRefresh: Boolean,
        scanId: Long
    ): Boolean {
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
                return false
            }
            NPLogger.w(
                TAG,
                "确认下载目录为空，将清空已下载歌曲列表: existing=${existingSongs.size}, " +
                    "root=$scanRootKey, previousRoot=${downloadedSongCatalog.rootKey}"
            )
            runCatching {
                managedDownloadArtifactCoordinator.reconcileEmptyConfirmed(
                    context = context,
                    rootKey = scanRootKey
                )
            }.onFailure { error ->
                NPLogger.w(TAG, "确认下载目录为空后清理 artifact 失败: ${error.message}", error)
            }
        } else if (songs.isNotEmpty()) {
            managedLibraryReconciler.reset()
        }
        return true
    }

    private suspend fun publishReloadedCatalogLocked(
        context: Context,
        folder: ScannedFolder,
        snapshot: DownloadLibrarySnapshot,
        songs: List<DownloadedSong>,
        forceRefresh: Boolean,
        scanId: Long,
        metadataRevisionAtScanStart: Long,
        catalogRevisionAtScanStart: Long
    ): ManagedLibraryRefreshOutcome? {
        if (port.isDownloadedSongDeletionActive()) {
            NPLogger.d(TAG, "下载删除进行中，拒绝发布过期目录扫描")
            return null
        }
        if (!folder.isCurrent()) return folder.superseded()
        if (metadataRevisionAtScanStart != downloadedSongCatalog.metadataRevision()) {
            NPLogger.d(TAG, "跳过过期下载目录扫描结果: metadata changed during scan")
            catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
            return ManagedLibraryRefreshOutcome.Preserved(
                ManagedLibraryRefreshPreserveReason.SUPERSEDED_BY_METADATA_CHANGE
            )
        }

        val existingSongs = downloadedSongCatalog.songs.value
        // 用开扫时记下的目录，不能在这里重新读：刚换的新目录还没扫过
        val scanRootKey = folder.rootKey
        // 同一根目录的扫描突然变空时先保留旧 catalog，因为 DocumentsProvider
        // 可能只返回了空游标或暂时无法列举。换根后的空目录可以直接采用
        // 只有完整扫描确认目录确实为空，或者应用内删除已经发布空结果时才清空旧 catalog
        if (!confirmEmptyScannedCatalog(
                context, snapshot, songs, existingSongs, scanRootKey, forceRefresh, scanId
            )
        ) {
            return ManagedLibraryRefreshOutcome.Preserved(ManagedLibraryRefreshPreserveReason.SUSPICIOUS_EMPTY_RESULT)
        }
        runCatching {
            managedDownloadArtifactCoordinator.reconcileCatalog(context, songs, scannedRootKey = scanRootKey)
        }.onFailure { error ->
            NPLogger.w(TAG, "扫描后回填下载 artifact 索引失败: ${error.message}", error)
        }
        if (existingSongs != songs) {
            if (
                !catalogPublication.publishScannedDownloadedSongsIfCurrent(
                    context = context,
                    songs = songs,
                    scanRootKey = scanRootKey,
                    expectedCatalogRevision = catalogRevisionAtScanStart,
                    expectedMetadataRevision = metadataRevisionAtScanStart,
                    isFolderCurrent = folder::isCurrent
                )
            ) {
                // 写下载记录要花时间，这期间也可能换目录
                if (!folder.isCurrent()) return folder.superseded()
                NPLogger.d(
                    TAG,
                    "跳过与 core/catalog 增量发布冲突的下载目录扫描: " +
                        "scanRoot=$scanRootKey"
                )
                catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
                return ManagedLibraryRefreshOutcome.Preserved(
                    ManagedLibraryRefreshPreserveReason.SUPERSEDED_BY_METADATA_CHANGE
                )
            }
            NPLogger.i(TAG, "已下载歌曲列表随扫描更新: previous=${existingSongs.size}, now=${songs.size}, root=$scanRootKey")
        } else if (!downloadedSongCatalog.ready || downloadedSongCatalog.rootKey != scanRootKey) {
            // 两个目录的歌一样时也要换掉目录标识，否则下次会误以为刚换过目录，扫到一遍空就清空
            synchronized(downloadedSongCatalog.mutationLock) {
                if (!folder.isCurrent()) return folder.superseded()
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
                    return ManagedLibraryRefreshOutcome.Preserved(
                        ManagedLibraryRefreshPreserveReason.SUPERSEDED_BY_METADATA_CHANGE
                    )
                }
                downloadedSongCatalog.updateIndex(buildDownloadedSongCatalogIndex(songs))
                downloadedSongCatalog.markReady()
                downloadedSongCatalog.updateRootKey(scanRootKey)
            }
        }
        return ManagedLibraryRefreshOutcome.Published(
            rootKey = scanRootKey,
            songCount = songs.size,
            audioFileNames = songs.mapNotNull(DownloadedSong::resolvedLocalFileName).toSet()
        )
    }

    private suspend fun refreshCatalogDuringFullLibraryDelete(
        context: Context
    ): ManagedLibraryRefreshOutcome {
        val preserved = ManagedLibraryRefreshOutcome.Preserved(
            ManagedLibraryRefreshPreserveReason.DOWNLOAD_CLEAR_IN_PROGRESS
        )
        // 后台删除回放没有界面删除会话，必须与它共用物理删除锁
        if (!downloadedSongDeletes.mutex.tryLock()) return preserved
        catalogRefresh.updateRefreshing(true)
        try {
            if (port.isDownloadedSongDeletionActive()) return preserved
            val lease = ManagedDownloadDirectoryMutationFence.acquireDeleteLeaseOrNull(context)
                ?: return preserved
            lease.use {
                val intent = PersistentDownloadedSongDeleteIntentStore.read(context)
                    ?: return preserved
                val rootKey = ManagedDownloadStorage.currentSnapshotCacheKey(context)
                if (intent.rootKey != rootKey || !port.isFullLibraryDeleteCancellationSettled(context)) {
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
                    if (!port.isFullLibraryDeleteCancellationSettled(context)) return@withLock preserved
                    val currentIntent = PersistentDownloadedSongDeleteIntentStore.read(context)
                    synchronized(downloadedSongCatalog.mutationLock) {
                        if (port.isDownloadedSongDeletionActive() ||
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
            NPLogger.w(TAG, "删除待收敛时刷新未能确认物理目录，保留现有 catalog: ${error.message}", error)
            return ManagedLibraryRefreshOutcome.Failed(error.message ?: error::class.java.simpleName)
        } finally {
            catalogRefresh.updateRefreshing(false)
            downloadedSongDeletes.mutex.unlock()
        }
    }

    internal fun scheduleFastIndexPersistence(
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
                        NPLogger.w(TAG, "写入 Managed SAF fast index 失败: ${error.message}", error)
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

    internal suspend fun rebuildDownloadedSongs(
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
                            downloadedSongBuilder.build(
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
                                "$failureLogPrefix: ${rebuildItem.audio.name} - ${error.message}",
                                error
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

    internal suspend fun scanLocalFilesAwaitImpl(
        context: Context,
        forceRefresh: Boolean = false
    ): ManagedLibraryRefreshOutcome {
        val waiter = CompletableDeferred<ManagedLibraryRefreshOutcome>()
        val appContext = context.applicationContext
        port.withCatalogRefreshMonitor {
            catalogRefresh.addWaiter(waiter)
            requestLocalScanLocked(appContext, forceRefresh)
        }
        try {
            return waiter.await()
        } finally {
            port.withCatalogRefreshMonitor {
                catalogRefresh.removeWaiter(waiter)
            }
        }
    }

    internal fun refreshDownloadDirectoryImpl(
        context: Context,
        operationId: String,
        onResult: suspend (ManagedLibraryRefreshOutcome) -> Unit
    ): Deferred<Unit> {
        val appContext = context.applicationContext
        port.withCatalogRefreshMonitor { catalogRefresh.addDirectoryRefreshOperation(operationId) }
        return scope.async {
            try {
                onResult(scanLocalFilesAwaitImpl(appContext, forceRefresh = true))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                runCatching { ManagedLibraryProcessingCoordinator.waitingForRetry(appContext, operationId) }
                NPLogger.w(TAG, "下载目录扫描收尾失败，保留处理状态: ${error.message}", error)
                throw error
            }
        }.also { task ->
            task.invokeOnCompletion {
                port.withCatalogRefreshMonitor {
                    catalogRefresh.removeDirectoryRefreshOperation(operationId)
                }
            }
        }
    }

    internal fun shouldCompleteProcessingAfterCatalogPublishImpl(
        state: ManagedLibraryProcessingState,
        migrationRequestActive: Boolean
    ): Boolean {
        val operationId = state.operationId
        if (operationId != null && port.withCatalogRefreshMonitor { catalogRefresh.isDirectoryRefreshOperation(operationId) }) return false
        // 迁移由 Worker 校验目标后结束，直接切换目录的等待态可由后续扫描收敛
        return when (state) {
            is ManagedLibraryProcessingState.Running ->
                state.phase == ManagedLibraryProcessingPhase.REBUILDING_INDEX &&
                    state.reason == ManagedLibraryProcessingReason.LEGACY_DATABASE_UPGRADE
            is ManagedLibraryProcessingState.WaitingForRetry ->
                (state.reason == ManagedLibraryProcessingReason.DIRECTORY_CHANGE &&
                    !migrationRequestActive) ||
                    (state.reason == ManagedLibraryProcessingReason.LEGACY_DATABASE_UPGRADE &&
                        state.phase == ManagedLibraryProcessingPhase.REBUILDING_INDEX)
            ManagedLibraryProcessingState.Idle -> false
        }
    }

    internal suspend fun restorePersistedDownloadedSongs(context: Context): Boolean {
        val persistedSongs = downloadedSongCatalogStore.restore(context)
        if (persistedSongs == null) {
            restoreFastIndexPreview(context)
            return false
        }
        val restoredSongs = filterMissingDeleteRecoveryPreview(context, persistedSongs)
        catalogPublication.publishDownloadedSongs(context, restoredSongs, persistCatalog = false)
        runCatching {
            managedDownloadArtifactCoordinator.reconcileCatalog(context, restoredSongs)
        }.onFailure { error ->
            NPLogger.w(TAG, "回填下载 artifact 索引失败: ${error.message}", error)
        }
        // Room 恢复会拒绝其他根目录的 catalog，因此访问 SAF 前先发布当前 catalog
        downloadedSongCatalog.updateRootKey(ManagedDownloadStorage.currentSnapshotRootKey(context))
        return true
    }

    internal suspend fun restoreFastIndexPreview(context: Context): Boolean {
        val rootKey = ManagedDownloadStorage.currentSnapshotRootKey(context)
        val snapshot = ManagedDownloadStorage.restoreFastIndexPreview(context) ?: return false
        val rebuildPlan = ManagedLibraryRebuilder.plan(
            snapshot = snapshot,
            allowIncompleteRootPreview = true
        )
        val songs = filterMissingDeleteRecoveryPreview(context, rebuildDownloadedSongs(
            context = context,
            snapshot = snapshot,
            rebuildPlan = rebuildPlan,
            failureLogPrefix = "解析 Managed fast index 预览失败",
            verifySnapshotReferences = false
        ))
        // 整理歌曲期间换了目录，这些歌就不能再显示出来
        if (songs.isEmpty() || rootKey != ManagedDownloadStorage.currentSnapshotRootKey(context)) return false
        catalogPublication.publishDownloadedSongs(context, songs, persistCatalog = false)
        downloadedSongCatalog.updateRootKey(rootKey)
        NPLogger.d(TAG, "从 Managed SAF fast index 恢复预览: songs=${songs.size}")
        return true
    }

    internal fun persistDownloadedSongsCatalog(
        context: Context,
        songs: List<DownloadedSong>
    ): Boolean {
        val persisted = downloadedSongCatalogStore.persist(context, songs)
        if (!persisted) {
            catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
        }
        return persisted
    }

    internal fun persistConfirmedEmptyDownloadedSongsCatalog(context: Context): Boolean {
        val persisted = downloadedSongCatalogStore.persistConfirmedEmpty(context)
        if (!persisted) {
            catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
        }
        return persisted
    }

    /** [folderGeneration] 是刚扫完的那一轮开始时的目录；之后换过目录就再扫一轮，等结果的人要的是新目录 */
    private fun consumePendingRefreshRequest(folderGeneration: Long): Boolean? = port.withCatalogRefreshMonitor {
        val folderChanged = folderGeneration != LocalStorageRootGeneration.current()
        val shouldRefreshAgain = catalogRefresh.pendingRefresh || folderChanged
        val shouldForceRefresh = catalogRefresh.pendingForceRefresh || folderChanged
        catalogRefresh.clearPendingRefresh()
        if (!shouldRefreshAgain) {
            catalogRefresh.updateActiveForceRefresh(false)
            return@withCatalogRefreshMonitor null
        }
        catalogRefresh.updateActiveForceRefresh(shouldForceRefresh)
        shouldForceRefresh
    }

    internal fun scanLocalFiles(context: Context, forceRefresh: Boolean = false) {
        val appContext = context.applicationContext
        port.withCatalogRefreshMonitor {
            requestLocalScanLocked(appContext, forceRefresh)
        }
    }
}

/** 一轮扫描开始时的下载目录 */
private class ScannedFolder(private val generation: Long, val rootKey: String) {
    fun isCurrent(): Boolean = generation == LocalStorageRootGeneration.current()

    fun superseded(): ManagedLibraryRefreshOutcome {
        NPLogger.i(TAG, "扫描期间换了下载目录，丢弃旧目录的结果: scanRoot=$rootKey")
        return ManagedLibraryRefreshOutcome.Preserved(ManagedLibraryRefreshPreserveReason.SUPERSEDED_BY_ROOT_CHANGE)
    }

    companion object {
        // 先记编号再读目录，中间换了目录也只会多扫一轮
        suspend fun current(context: Context) = ScannedFolder(
            generation = LocalStorageRootGeneration.current(),
            rootKey = ManagedDownloadStorage.currentSnapshotRootKey(context)
        )
    }
}

/** 连续两遍空结果才能清空下载列表，这样的一轮没有读成目录，前面的空结果就不再算数 */
private fun ManagedLibraryRefreshOutcome.interruptsEmptyScans(): Boolean = when (this) {
    is ManagedLibraryRefreshOutcome.Published -> false
    is ManagedLibraryRefreshOutcome.Failed -> true
    is ManagedLibraryRefreshOutcome.Preserved -> when (reason) {
        ManagedLibraryRefreshPreserveReason.INCOMPLETE_ROOT_ENUMERATION,
        ManagedLibraryRefreshPreserveReason.INCOMPLETE_METADATA_READ,
        ManagedLibraryRefreshPreserveReason.SUPERSEDED_BY_METADATA_CHANGE,
        ManagedLibraryRefreshPreserveReason.SUPERSEDED_BY_ROOT_CHANGE -> true
        ManagedLibraryRefreshPreserveReason.DOWNLOAD_CLEAR_IN_PROGRESS,
        ManagedLibraryRefreshPreserveReason.EMPTY_ROOT_CONFIRMATION_PENDING,
        ManagedLibraryRefreshPreserveReason.SUSPICIOUS_EMPTY_RESULT -> false
    }
}

internal interface DownloadCatalogScanPort {
    suspend fun awaitAllDownloadedSongDeletions(): Boolean

    fun isDownloadedSongDeletionActive(): Boolean

    suspend fun isFullLibraryDeleteCancellationSettled(context: Context): Boolean

    fun schedulePostponedArtifactRecovery(context: Context, publishedRootKey: String?)

    fun <T> withCatalogRefreshMonitor(block: () -> T): T

    suspend fun endDirectoryChange(context: Context, operationId: String)
}
