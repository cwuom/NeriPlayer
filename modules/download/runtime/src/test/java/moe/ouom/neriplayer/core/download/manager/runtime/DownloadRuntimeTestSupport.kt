package moe.ouom.neriplayer.core.download.manager.runtime

import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import moe.ouom.neriplayer.core.download.manager.commit.DownloadFinalization
import moe.ouom.neriplayer.core.download.manager.wiring.DownloadRuntimeDependencies
import moe.ouom.neriplayer.core.download.manager.wiring.GlobalDownloadManagerRuntimeWiring
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators

internal class DownloadRuntimeTestSupport {
    private val manager = GlobalDownloadManager
    val audio = buildAudioDownloadCollaborators()
    val dependencies = DownloadRuntimeDependencies(audio, DownloadOptimisticCatalogEntry(manager.downloadedSongCatalog))
    val wiring = GlobalDownloadManagerRuntimeWiring(audio, dependencies)

    fun postCoreRecovery(
        finalization: DownloadFinalization = manager.finalization,
        cancellation: AudioDownloadCancellation = audio.cancellation
    ) = DownloadPostCoreOperationRecovery(
        manager.admission, manager.assetEnrichmentCoordinator, manager.batchPresentation,
        manager.downloadCancellation, manager.downloadRuntime, manager.executionState,
        finalization, manager.managedDownloadArtifactCoordinator, manager.networkPolicy,
        manager.recoveryLease, manager.taskStore, cancellation, audio.operationRegistry,
        dependencies.downloadTaskPresentationUpdates, wiring.downloadBatchFinalizationLookup,
        dependencies.downloadInvalidCoreRecovery
    )
}
