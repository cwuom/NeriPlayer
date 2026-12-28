package moe.ouom.neriplayer.core.download.manager.recovery

import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import moe.ouom.neriplayer.core.download.manager.commit.DownloadFinalization
import moe.ouom.neriplayer.core.download.manager.commit.DownloadFinalizedPublication
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadExistingAudio
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import org.mockito.Mockito.mock

internal fun artifactRecoveryForTest(
    metadataStore: DownloadedAudioMetadataStore = GlobalDownloadManager.downloadedAudioMetadataStore,
    finalization: DownloadFinalization = GlobalDownloadManager.finalization,
    publication: DownloadFinalizedPublication = GlobalDownloadManager.finalizedPublication
): DownloadArtifactRecovery {
    val manager = GlobalDownloadManager
    return DownloadArtifactRecovery(
        manager.admission, manager.catalogPublication, manager.downloadAdmissionGate, manager.downloadRuntime,
        metadataStore, finalization, publication, manager.managedDownloadArtifactCoordinator, manager.recoveryLease,
        manager.scope, manager.startupRecoveryState, DownloadOptimisticCatalogEntry(manager.downloadedSongCatalog),
        mock(DownloadExistingAudio::class.java)
    )
}
