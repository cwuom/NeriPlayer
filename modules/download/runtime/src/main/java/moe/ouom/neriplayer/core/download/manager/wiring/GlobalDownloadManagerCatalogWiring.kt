package moe.ouom.neriplayer.core.download.manager.wiring

import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearArtifacts
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearCoordinator
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearFence
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearRecovery
import moe.ouom.neriplayer.core.download.manager.batch.GlobalDownloadManagerClearCoordinatorPort
import moe.ouom.neriplayer.core.download.manager.batch.GlobalDownloadManagerClearRecoveryPort
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogArtifacts
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogDeleteFiles
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogDeletion
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadDeleteWaitingTasks
import moe.ouom.neriplayer.core.download.manager.catalog.delete.GlobalDownloadManagerCatalogDeleteFilesPort
import moe.ouom.neriplayer.core.download.manager.catalog.delete.GlobalDownloadManagerCatalogDeletionPort
import moe.ouom.neriplayer.core.download.manager.catalog.delete.GlobalDownloadManagerDeleteWaitingTasksPort
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.DownloadCatalogMetadata
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.DownloadCatalogScan
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.GlobalDownloadManagerCatalogMetadataPort
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.GlobalDownloadManagerCatalogScanPort
import moe.ouom.neriplayer.core.download.manager.catalog.playback.DownloadCatalogPlayback
import moe.ouom.neriplayer.core.download.manager.catalog.playback.GlobalDownloadManagerCatalogPlaybackPort
import moe.ouom.neriplayer.core.download.manager.commit.DownloadCommitArtifacts
import moe.ouom.neriplayer.core.download.manager.commit.DownloadCoreCommit
import moe.ouom.neriplayer.core.download.manager.commit.DownloadCorePublicationRecovery
import moe.ouom.neriplayer.core.download.manager.commit.DownloadEnrichment
import moe.ouom.neriplayer.core.download.manager.commit.DownloadFinalization
import moe.ouom.neriplayer.core.download.manager.commit.DownloadFinalizedPublication
import moe.ouom.neriplayer.core.download.manager.commit.GlobalDownloadManagerCommitArtifactsPort
import moe.ouom.neriplayer.core.download.manager.commit.GlobalDownloadManagerCoreCommitPort
import moe.ouom.neriplayer.core.download.manager.commit.GlobalDownloadManagerCorePublicationRecoveryPort
import moe.ouom.neriplayer.core.download.manager.commit.GlobalDownloadManagerEnrichmentPort
import moe.ouom.neriplayer.core.download.manager.commit.GlobalDownloadManagerFinalizationPort
import moe.ouom.neriplayer.core.download.manager.commit.GlobalDownloadManagerFinalizedPublicationPort
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators

internal class GlobalDownloadManagerCatalogWiring {
    private val audio = buildAudioDownloadCollaborators()

    val catalogPlayback = DownloadCatalogPlayback(
        scope = GlobalDownloadManager.scope,
        audioOperations = audio.operationRegistry,
        audioPlayback = audio.playbackCoordinator,
        catalogPublication = GlobalDownloadManager.catalogPublication,
        completedAudioReferences = audio.completedAudioReferenceRegistry,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        downloadedPlayback = GlobalDownloadManager.downloadedPlayback,
        downloadedSongBuilder = GlobalDownloadManager.downloadedSongBuilder,
        downloadedSongCatalog = GlobalDownloadManager.downloadedSongCatalog,
        port = GlobalDownloadManagerCatalogPlaybackPort
    )

    val catalogScan = DownloadCatalogScan(
        scope = GlobalDownloadManager.scope,
        catalogPersistence = GlobalDownloadManager.catalogPersistence,
        catalogPublication = GlobalDownloadManager.catalogPublication,
        catalogRefresh = GlobalDownloadManager.catalogRefresh,
        downloadedSongBuildDispatcher = GlobalDownloadManager.downloadedSongBuildDispatcher,
        downloadedSongBuilder = GlobalDownloadManager.downloadedSongBuilder,
        downloadedSongCatalog = GlobalDownloadManager.downloadedSongCatalog,
        downloadedSongCatalogStore = GlobalDownloadManager.downloadedSongCatalogStore,
        downloadedSongDeletes = GlobalDownloadManager.downloadedSongDeletes,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        managedLibraryReconciler = GlobalDownloadManager.managedLibraryReconciler,
        port = GlobalDownloadManagerCatalogScanPort
    )

    val catalogMetadata = DownloadCatalogMetadata(
        scope = GlobalDownloadManager.scope,
        catalogPublication = GlobalDownloadManager.catalogPublication,
        downloadRuntime = GlobalDownloadManager.downloadRuntime,
        downloadedAudioMetadataStore = GlobalDownloadManager.downloadedAudioMetadataStore,
        downloadedSongBuilder = GlobalDownloadManager.downloadedSongBuilder,
        downloadedSongCatalog = GlobalDownloadManager.downloadedSongCatalog,
        port = GlobalDownloadManagerCatalogMetadataPort
    )

    val catalogArtifacts = DownloadCatalogArtifacts(
        executionState = GlobalDownloadManager.executionState,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator
    )

    val corePublicationRecovery = DownloadCorePublicationRecovery(
        admission = GlobalDownloadManager.admission,
        audioCancellation = audio.cancellation,
        audioOperations = audio.operationRegistry,
        batchRequests = GlobalDownloadManager.batchRequests,
        corePublicationCoordinator = GlobalDownloadManager.corePublicationCoordinator,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        downloadedAudioMetadataStore = GlobalDownloadManager.downloadedAudioMetadataStore,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        requestGenerationTracker = GlobalDownloadManager.requestGenerationTracker,
        port = GlobalDownloadManagerCorePublicationRecoveryPort
    )

    val commitArtifacts = DownloadCommitArtifacts(
        scope = GlobalDownloadManager.scope,
        audioReferences = audio.references,
        cancellationRecovery = GlobalDownloadManager.cancellationRecovery,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        downloadedAudioMetadataStore = GlobalDownloadManager.downloadedAudioMetadataStore,
        executionState = GlobalDownloadManager.executionState,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        taskStore = GlobalDownloadManager.taskStore,
        terminalTemporaryWriteCleanup = GlobalDownloadManager.terminalTemporaryWriteCleanup,
        port = GlobalDownloadManagerCommitArtifactsPort
    )

    val clearArtifacts = DownloadClearArtifacts(
        cancellationRecovery = GlobalDownloadManager.cancellationRecovery,
        catalogArtifacts = catalogArtifacts,
        clearProgress = GlobalDownloadManager.clearProgress,
        commitArtifacts = commitArtifacts,
        downloadClear = GlobalDownloadManager.downloadClear
    )

    val finalizedPublication = DownloadFinalizedPublication(
        admission = GlobalDownloadManager.admission,
        audioOperations = audio.operationRegistry,
        audioReferences = audio.references,
        batchRequests = GlobalDownloadManager.batchRequests,
        commitArtifacts = commitArtifacts,
        completedAudioReferences = audio.completedAudioReferenceRegistry,
        corePublicationCoordinator = GlobalDownloadManager.corePublicationCoordinator,
        downloadRuntime = GlobalDownloadManager.downloadRuntime,
        downloadedAudioMetadataStore = GlobalDownloadManager.downloadedAudioMetadataStore,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        taskStore = GlobalDownloadManager.taskStore,
        port = GlobalDownloadManagerFinalizedPublicationPort
    )

    val clearCoordinator = DownloadClearCoordinator(
        scope = GlobalDownloadManager.scope,
        assetEnrichmentCoordinator = GlobalDownloadManager.assetEnrichmentCoordinator,
        audioCancellation = audio.cancellation,
        audioOperations = audio.operationRegistry,
        batchPresentations = GlobalDownloadManager.batchPresentations,
        cancellationRecovery = GlobalDownloadManager.cancellationRecovery,
        catalogArtifacts = catalogArtifacts,
        clearArtifacts = clearArtifacts,
        clearProgress = GlobalDownloadManager.clearProgress,
        commitArtifacts = commitArtifacts,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        downloadClear = GlobalDownloadManager.downloadClear,
        downloadRuntime = GlobalDownloadManager.downloadRuntime,
        executionState = GlobalDownloadManager.executionState,
        port = GlobalDownloadManagerClearCoordinatorPort
    )

    val enrichment = DownloadEnrichment(
        admission = GlobalDownloadManager.admission,
        audioSidecars = audio.sidecars,
        commitArtifacts = commitArtifacts,
        corePublicationCoordinator = GlobalDownloadManager.corePublicationCoordinator,
        corePublicationRecovery = corePublicationRecovery,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        downloadedAudioMetadataStore = GlobalDownloadManager.downloadedAudioMetadataStore,
        executionState = GlobalDownloadManager.executionState,
        finalizedPublication = finalizedPublication,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        port = GlobalDownloadManagerEnrichmentPort
    )

    val clearFence = DownloadClearFence(
        clearCoordinator = clearCoordinator,
        downloadAdmissionGate = GlobalDownloadManager.downloadAdmissionGate,
        downloadClear = GlobalDownloadManager.downloadClear,
        taskStore = GlobalDownloadManager.taskStore
    )

    val coreCommit = DownloadCoreCommit(
        admission = GlobalDownloadManager.admission,
        assetEnrichmentCoordinator = GlobalDownloadManager.assetEnrichmentCoordinator,
        audioCancellation = audio.cancellation,
        audioOperations = audio.operationRegistry,
        audioReferences = audio.references,
        catalogArtifacts = catalogArtifacts,
        catalogPublication = GlobalDownloadManager.catalogPublication,
        corePublicationCoordinator = GlobalDownloadManager.corePublicationCoordinator,
        corePublicationRecovery = corePublicationRecovery,
        downloadedAudioMetadataStore = GlobalDownloadManager.downloadedAudioMetadataStore,
        enrichment = enrichment,
        executionState = GlobalDownloadManager.executionState,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        port = GlobalDownloadManagerCoreCommitPort
    )

    val clearRecovery = DownloadClearRecovery(
        scope = GlobalDownloadManager.scope,
        assetEnrichmentCoordinator = GlobalDownloadManager.assetEnrichmentCoordinator,
        audioOperations = audio.operationRegistry,
        catalogPersistence = GlobalDownloadManager.catalogPersistence,
        catalogPublication = GlobalDownloadManager.catalogPublication,
        catalogScan = catalogScan,
        clearCoordinator = clearCoordinator,
        clearFence = clearFence,
        deleteRecoveryCatalog = GlobalDownloadManager.deleteRecoveryCatalog,
        downloadClear = GlobalDownloadManager.downloadClear,
        downloadedSongCatalog = GlobalDownloadManager.downloadedSongCatalog,
        downloadedSongDeletes = GlobalDownloadManager.downloadedSongDeletes,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        scheduling = GlobalDownloadManager.scheduling,
        port = GlobalDownloadManagerClearRecoveryPort
    )

    val finalization = DownloadFinalization(
        admission = GlobalDownloadManager.admission,
        catalogArtifacts = catalogArtifacts,
        catalogPublication = GlobalDownloadManager.catalogPublication,
        commitArtifacts = commitArtifacts,
        completedAudioReferences = audio.completedAudioReferenceRegistry,
        coreCommit = coreCommit,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        downloadRuntime = GlobalDownloadManager.downloadRuntime,
        downloadedAudioMetadataStore = GlobalDownloadManager.downloadedAudioMetadataStore,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        scheduling = GlobalDownloadManager.scheduling,
        taskStore = GlobalDownloadManager.taskStore,
        port = GlobalDownloadManagerFinalizationPort
    )

    val catalogDeletion = DownloadCatalogDeletion(
        scope = GlobalDownloadManager.scope,
        catalogPublication = GlobalDownloadManager.catalogPublication,
        clearRecovery = clearRecovery,
        downloadAdmissionGate = GlobalDownloadManager.downloadAdmissionGate,
        downloadedSongCatalog = GlobalDownloadManager.downloadedSongCatalog,
        downloadedSongDeletes = GlobalDownloadManager.downloadedSongDeletes,
        scheduling = GlobalDownloadManager.scheduling,
        port = GlobalDownloadManagerCatalogDeletionPort
    )

    val deleteWaitingTasks = DownloadDeleteWaitingTasks(
        scope = GlobalDownloadManager.scope,
        admission = GlobalDownloadManager.admission,
        audioNetworkRecovery = audio.networkRecovery,
        batchPresentation = GlobalDownloadManager.batchPresentation,
        batchPresentations = GlobalDownloadManager.batchPresentations,
        cancellationRecovery = GlobalDownloadManager.cancellationRecovery,
        catalogDeletion = catalogDeletion,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        scheduling = GlobalDownloadManager.scheduling,
        taskStore = GlobalDownloadManager.taskStore,
        port = GlobalDownloadManagerDeleteWaitingTasksPort
    )

    val catalogDeleteFiles = DownloadCatalogDeleteFiles(
        audioOperations = audio.operationRegistry,
        catalogDeletion = catalogDeletion,
        catalogPersistence = GlobalDownloadManager.catalogPersistence,
        catalogPublication = GlobalDownloadManager.catalogPublication,
        catalogScan = catalogScan,
        clearCoordinator = clearCoordinator,
        clearFence = clearFence,
        clearRecovery = clearRecovery,
        downloadedSongCatalog = GlobalDownloadManager.downloadedSongCatalog,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        taskStore = GlobalDownloadManager.taskStore,
        port = GlobalDownloadManagerCatalogDeleteFilesPort
    )
}
