package moe.ouom.neriplayer.core.download.manager.catalog

import android.content.Context
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.core.download.CatalogPublishMode
import moe.ouom.neriplayer.core.download.FastIndexPersistenceRequest
import moe.ouom.neriplayer.core.download.PendingCatalogPersistRequest
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogDelta
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogStore
import moe.ouom.neriplayer.core.download.catalog.applyDownloadedSongCatalogDelta
import moe.ouom.neriplayer.core.download.catalog.buildDownloadedSongCatalogDelta
import moe.ouom.neriplayer.core.download.catalog.buildDownloadedSongCatalogIndex
import moe.ouom.neriplayer.core.download.manager.admission.isDownloadClearFenceActive
import moe.ouom.neriplayer.core.download.manager.state.DownloadCatalogPersistenceState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongDeleteState
import moe.ouom.neriplayer.data.local.storage.LocalAssetInvalidationBus
import moe.ouom.neriplayer.data.local.storage.LocalStorageRootGeneration
import moe.ouom.neriplayer.data.model.download.DownloadedSong

internal const val DOWNLOAD_CATALOG_PERSIST_DEBOUNCE_MS = 1_200L
internal const val DOWNLOAD_CATALOG_PERSIST_MAX_WAIT_MS = 10_000L
internal const val DOWNLOAD_CATALOG_DELTA_MAX_ENTRIES = 2_048
internal const val DOWNLOAD_CATALOG_RECONCILE_DELAY_MS = 1_200L

internal fun changedDownloadedSongKeys(
    previousSongs: List<DownloadedSong>,
    currentSongs: List<DownloadedSong>
): Set<String> {
    fun keyOf(song: DownloadedSong): String {
        return song.stableKey?.takeIf(String::isNotBlank)
            ?: song.filePath
    }
    val previousByKey = previousSongs.associateBy(::keyOf)
    val currentByKey = currentSongs.associateBy(::keyOf)
    return (previousByKey.keys + currentByKey.keys)
        .filterTo(linkedSetOf()) { key ->
            previousByKey[key] != currentByKey[key]
        }
}

internal class DownloadCatalogPublication(
    private val scope: CoroutineScope,
    private val downloadedSongCatalog: DownloadedSongCatalogState,
    private val downloadedSongDeletes: DownloadedSongDeleteState,
    private val catalogPersistence: DownloadCatalogPersistenceState<FastIndexPersistenceRequest>,
    private val downloadedSongCatalogStore: DownloadedSongCatalogStore,
    private val port: DownloadCatalogPublicationPort
) {
    fun publishDownloadedSongs(
        context: Context,
        songs: List<DownloadedSong>,
        persistCatalog: Boolean,
        catalogPublishMode: CatalogPublishMode = CatalogPublishMode.FULL
    ) {
        synchronized(downloadedSongCatalog.mutationLock) {
            val visibleSongs = downloadedSongDeletes.visibility.filterVisible(songs)
            val previousSongs = downloadedSongCatalog.songs.value
            val changedSongKeys = changedDownloadedSongKeys(
                previousSongs = previousSongs,
                currentSongs = visibleSongs
            )
            val catalogDelta = if (
                catalogPublishMode == CatalogPublishMode.DELTA &&
                    visibleSongs == songs
            ) {
                buildDownloadedSongCatalogDelta(
                    previousSongs = previousSongs,
                    currentSongs = visibleSongs
                )
            } else {
                null
            }
            // 先发布索引再通知列表, 避免界面首帧看到歌曲时索引仍为空
            downloadedSongCatalog.updateIndex(
                if (catalogDelta != null && downloadedSongCatalog.ready) {
                    applyDownloadedSongCatalogDelta(
                        previousIndex = downloadedSongCatalog.index,
                        previousSongs = previousSongs,
                        currentSongs = visibleSongs
                    )
                } else {
                    buildDownloadedSongCatalogIndex(visibleSongs)
                }
            )
            downloadedSongCatalog.markReady()
            downloadedSongCatalog.publishSongs(visibleSongs)
            downloadedSongCatalog.advancePersistenceRevision()
            LocalAssetInvalidationBus.bumpSongs(changedSongKeys)
            downloadedSongCatalog.bumpPresenceVersion()
            if (
                persistCatalog && visibleSongs == songs &&
                    (catalogDelta == null || !catalogDelta.isEmpty)
            ) {
                scheduleDownloadedSongsCatalogPersist(
                    context = context,
                    delta = catalogDelta
                )
            }
        }
    }

    fun publishScannedDownloadedSongsIfCurrent(
        context: Context,
        songs: List<DownloadedSong>,
        scanRootKey: String?,
        expectedCatalogRevision: Long,
        expectedMetadataRevision: Long,
        isFolderCurrent: () -> Boolean = { true }
    ): Boolean {
        synchronized(downloadedSongCatalog.mutationLock) {
            if (
                !isFolderCurrent() ||
                    downloadedSongCatalog.persistenceRevision() != expectedCatalogRevision ||
                    downloadedSongCatalog.metadataRevision() != expectedMetadataRevision
            ) {
                return false
            }
            publishDownloadedSongs(context, songs, persistCatalog = true)
            downloadedSongCatalog.updateRootKey(scanRootKey)
            return true
        }
    }

    fun scheduleDownloadedSongsCatalogPersist(
        context: Context,
        delta: DownloadedSongCatalogDelta? = null
    ) {
        val appContext = context.applicationContext
        val expectedRevision = downloadedSongCatalog.persistenceRevision()
        val folderGeneration = LocalStorageRootGeneration.current()
        synchronized(catalogPersistence.lock) {
            catalogPersistence.accumulateDelta(delta, DOWNLOAD_CATALOG_DELTA_MAX_ENTRIES)
            val generation = catalogPersistence.nextPersistGeneration()
            val delayMs = catalogPersistence.persistDelayMs(
                nowMs = System.nanoTime() / 1_000_000L,
                debounceMs = DOWNLOAD_CATALOG_PERSIST_DEBOUNCE_MS,
                maxWaitMs = DOWNLOAD_CATALOG_PERSIST_MAX_WAIT_MS
            )
            catalogPersistence.cancelPersistJob()
            catalogPersistence.attachPersistJob(scope.launch {
                delay(delayMs.milliseconds)
                catalogPersistence.mutex.withLock {
                    val (request, songs) = takePersistRequest(generation, expectedRevision, folderGeneration)
                        ?: return@withLock
                    persistCatalogRequest(appContext, request, songs)
                    scheduleDeferredCatalogBackup(appContext)
                }
            })
        }
    }

    /** 拿到写入权后才取走增量，排队期间被新任务取代时增量会留给新任务 */
    private fun takePersistRequest(
        generation: Long,
        expectedRevision: Long,
        folderGeneration: Long
    ): Pair<PendingCatalogPersistRequest, List<DownloadedSong>>? {
        synchronized(downloadedSongCatalog.mutationLock) {
            synchronized(catalogPersistence.lock) {
                if (catalogPersistence.persistGeneration() != generation) return null
                val drained = catalogPersistence.drainPendingDelta()
                if (
                    downloadedSongCatalog.persistenceRevision() != expectedRevision ||
                        LocalStorageRootGeneration.current() != folderGeneration
                ) {
                    // 这批增量随旧修订作废，不能让完整备份继续推迟
                    // 等待期间换了目录也一样：保存时认的是当前目录，旧目录的歌会存到新目录名下
                    downloadedSongCatalogStore.requireFullBackup()
                    return null
                }
                return PendingCatalogPersistRequest(
                    expectedRevision = expectedRevision,
                    full = drained.full,
                    delta = drained.delta.takeUnless { it.isEmpty }
                ) to downloadedSongCatalog.songs.value
            }
        }
    }

    private fun persistCatalogRequest(
        appContext: Context,
        request: PendingCatalogPersistRequest,
        songs: List<DownloadedSong>
    ) {
        if (request.full || request.delta == null) {
            port.persistDownloadedSongsCatalog(appContext, songs)
            return
        }
        val persisted = downloadedSongCatalogStore.persistDelta(
            context = appContext,
            delta = request.delta,
            snapshot = songs
        )
        if (!persisted) {
            port.persistDownloadedSongsCatalog(appContext, songs)
        }
    }

    /** 只在持有写入锁时调用：连续下载停下来之后由它补写最后一份完整备份 */
    private fun scheduleDeferredCatalogBackup(appContext: Context) {
        val delayMs = downloadedSongCatalogStore.pendingBackupDelayMs() ?: return
        if (catalogPersistence.backupJob?.isActive == true) return
        catalogPersistence.attachBackupJob(scope.launch {
            delay(delayMs.milliseconds)
            catalogPersistence.mutex.withLock {
                catalogPersistence.clearBackupJob()
                // 等待期间可能已整份写过一次，间隔要从那次重新算
                if ((downloadedSongCatalogStore.pendingBackupDelayMs() ?: 0L) > 0L) {
                    scheduleDeferredCatalogBackup(appContext)
                } else {
                    downloadedSongCatalogStore.flushPendingBackup(appContext)
                }
            }
        })
    }

    fun cancelScheduledDownloadedSongsCatalogPersist() {
        synchronized(catalogPersistence.lock) {
            catalogPersistence.nextPersistGeneration()
            catalogPersistence.cancelPersistJob()
            catalogPersistence.clearPersistJob()
            catalogPersistence.discardPendingDelta()
        }
    }

    fun scheduleCatalogReconcile(context: Context, forceRefresh: Boolean) {
        val appContext = context.applicationContext
        synchronized(catalogPersistence.lock) {
            catalogPersistence.requestReconcile(forceRefresh)
            // 清空期间只保留对账意图，避免延迟扫描把已清空的目录重新发布
            if (isDownloadClearFenceActive(appContext)) {
                return
            }
            if (catalogPersistence.reconcileJob?.isActive == true) {
                return
            }
            catalogPersistence.attachReconcileJob(scope.launch {
                delay(DOWNLOAD_CATALOG_RECONCILE_DELAY_MS.milliseconds)
                if (!port.awaitAllDownloadedSongDeletions()) {
                    // 删除仍未收敛时保留对账意图，等待删除完成后的明确触发，
                    // 不能把超时当作目录已经稳定，也不能在后台无限轮询
                    synchronized(catalogPersistence.lock) {
                        catalogPersistence.clearReconcileJob()
                    }
                    return@launch
                }
                if (isDownloadClearFenceActive(appContext)) {
                    synchronized(catalogPersistence.lock) {
                        catalogPersistence.clearReconcileJob()
                    }
                    return@launch
                }
                val shouldForceRefresh = synchronized(catalogPersistence.lock) {
                    val requestedForceRefresh = catalogPersistence.takeReconcileForceRefresh()
                    catalogPersistence.clearReconcileJob()
                    requestedForceRefresh
                }
                if (isDownloadClearFenceActive(appContext)) {
                    return@launch
                }
                port.scanLocalFiles(appContext, forceRefresh = shouldForceRefresh)
            })
        }
    }
}

internal interface DownloadCatalogPublicationPort {
    suspend fun awaitAllDownloadedSongDeletions(): Boolean

    fun persistDownloadedSongsCatalog(context: Context, songs: List<DownloadedSong>): Boolean

    fun scanLocalFiles(context: Context, forceRefresh: Boolean)
}
