package moe.ouom.neriplayer.core.download.manager.catalog

import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.GlobalDownloadManager

internal fun captureCatalogForTest(): () -> Unit {
    val manager = GlobalDownloadManager
    val catalog = manager.downloadedSongCatalog
    val restoreIndex = catalog.captureIndexStateForTest()
    val songs = catalog.songs.value
    val clips = catalog.legacyPreviewClips.value
    val revision = catalog.persistenceRevision()
    val metadata = catalog.metadataRevision()
    val presence = catalog.presenceVersion.value
    val scan = manager.catalogRefresh.scanSequence()
    val generation = manager.catalogPersistence.persistGeneration()
    val restoreWork = manager.catalogPersistence.captureScheduledWorkForTest()
    return {
        synchronized(catalog.mutationLock) {
            restoreIndex()
            catalog.publishSongs(songs)
            catalog.updateLegacyPreviewClips(clips)
            catalog.restoreCountersForTest(revision, metadata, presence)
        }
        manager.catalogRefresh.restoreScanSequenceForTest(scan)
        manager.catalogPersistence.restorePersistGenerationForTest(generation)
        restoreWork()
    }
}

internal class PlaybackCatalogTestSupport {
    private val manager = GlobalDownloadManager
    private val refresh = manager.catalogRefresh
    private val placeholder = Job()
    private val restoreCatalog = captureCatalogForTest()
    private val previous = refresh.refreshJob
    private val activeForce = refresh.activeForceRefresh
    private val pending = refresh.pendingRefresh
    private val pendingForce = refresh.pendingForceRefresh
    private val refreshing = refresh.isRefreshing.value

    fun holdRefresh() = synchronized(manager) {
        refresh.overrideForTest(placeholder, true, false, false)
    }

    private fun scheduledJobs() = with(manager.catalogPersistence) {
        listOfNotNull(persistJob, reconcileJob, fastIndexJob, backupJob)
    }

    // 持有发布锁，确保新扫描在改变曲库之前退出
    suspend fun observeRefresh(block: () -> Unit) = manager.downloadedSongCatalog.metadataSyncMutex.withLock {
        val existing = scheduledJobs()
        var scan: Job? = null
        val waiters = synchronized(manager) {
            refresh.overrideForTest(null, false, false, false)
            refresh.waitersSnapshot().onEach(refresh::removeWaiter)
        }
        try {
            synchronized(manager) {
                try {
                    block()
                } finally {
                    scan = refresh.refreshJob
                    scan?.cancel()
                }
            }
        } finally {
            try {
                withTimeout(10_000L) {
                    scan?.join()
                    (scheduledJobs() - existing.toSet()).forEach { it.cancelAndJoin() }
                }
            } finally {
                synchronized(manager) {
                    waiters.forEach(refresh::addWaiter)
                    holdRefresh()
                }
            }
        }
    }

    suspend fun restore() {
        placeholder.cancelAndJoin()
        synchronized(manager) {
            refresh.overrideForTest(previous, activeForce, pending, pendingForce)
            refresh.updateRefreshing(refreshing)
        }
        restoreCatalog()
    }
}
