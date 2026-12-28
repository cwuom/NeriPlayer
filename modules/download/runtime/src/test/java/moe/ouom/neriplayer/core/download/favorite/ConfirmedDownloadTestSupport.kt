package moe.ouom.neriplayer.core.download.favorite

import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadExistingAudio
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.manager.wiring.DownloadRuntimeDependencies
import moe.ouom.neriplayer.core.download.manager.wiring.GlobalDownloadManagerRuntimeWiring
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import org.mockito.Mockito.mock

internal class ConfirmedDownloadTestSupport(private val context: Context) {
    private val manager = GlobalDownloadManager
    private val audio = buildAudioDownloadCollaborators()
    val catalog = DownloadedSongCatalogState()
    val dependencies = DownloadRuntimeDependencies(audio, DownloadOptimisticCatalogEntry(catalog))
    val wiring = GlobalDownloadManagerRuntimeWiring(
        audio, dependencies,
        DownloadExistingAudio(
            manager.catalogPlayback, mock(DownloadCatalogPublication::class.java), manager.downloadCancellation,
            manager.downloadRuntime, manager.downloadedAudioMetadataStore, manager.downloadedSongBuilder,
            catalog, audio.operationRegistry, audio.sidecars
        )
    )

    suspend fun <T> withAttempt(song: SongItem, block: suspend (Long, Long) -> T): T {
        val key = song.stableKey()
        val generation = manager.requestGenerationTracker.begin(listOf(song)).generation
        val cache = ManagedDownloadStorage.snapshotCacheStoreForTest()
        val previous = cache.captureSnapshot(context, restorePersisted = false)
        try {
            val attempt = manager.taskStore.ensureDownloadTasks(listOf(song)).getValue(key)
            return block(generation, attempt)
        } finally {
            manager.requestGenerationTracker.invalidate(setOf(key))
            manager.executionState.dropArtifactLeaseForTest(key)
            if (cache.cachedSnapshot(context, restorePersisted = false) !== previous.snapshot) {
                previous.snapshot?.let { cache.putSnapshot(context, previous.cacheKey, it) }
                    ?: ManagedDownloadStorage.invalidateSnapshotForTest()
            }
        }
    }
}
