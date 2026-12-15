package moe.ouom.neriplayer.core.download.manager.wiring

import moe.ouom.neriplayer.core.download.manager.batch.BatchDownloadStartupGate
import moe.ouom.neriplayer.core.download.manager.batch.BatchMemberStallSettlement
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchMemberSettlement
import moe.ouom.neriplayer.core.download.manager.catalog.playback.DownloadCatalogPlayback
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogArtifacts
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearCoordinator
import moe.ouom.neriplayer.core.download.manager.commit.DownloadCommitArtifacts
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.manager.batch.prepare.DownloadBatchArtifactPreparation
import moe.ouom.neriplayer.core.download.manager.batch.recovery.DownloadBatchFinalizationLookup
import moe.ouom.neriplayer.core.download.manager.batch.recovery.DownloadBatchHostScheduling
import moe.ouom.neriplayer.core.download.manager.batch.prepare.DownloadBatchPreparation
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchRecovery
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchStartup
import moe.ouom.neriplayer.core.download.manager.batch.DownloadTaskCancellation
import moe.ouom.neriplayer.core.download.manager.batch.clear.DownloadTaskClear
import moe.ouom.neriplayer.core.download.manager.batch.clear.DownloadTaskClearConvergence
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import moe.ouom.neriplayer.core.download.manager.facade.DownloadExecution
import moe.ouom.neriplayer.core.download.manager.facade.DownloadInteraction
import moe.ouom.neriplayer.core.download.manager.facade.DownloadMigrationRecovery
import moe.ouom.neriplayer.core.download.manager.facade.DownloadRecoveryCandidates
import moe.ouom.neriplayer.core.download.manager.facade.DownloadRecoveryTriggers
import moe.ouom.neriplayer.core.download.manager.facade.DownloadStartup
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskInteraction
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import moe.ouom.neriplayer.core.download.manager.facade.GlobalDownloadManagerInteractionPort
import moe.ouom.neriplayer.core.download.manager.facade.GlobalDownloadManagerRecoveryTriggersPort
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadArtifactRecovery
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadCoreAudioLookup
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadInvalidCoreRecovery
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadPendingRecovery
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadStartupStateRestore
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadConfirmedTransfer
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadExistingAudio
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadNetworkPolicy
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadOperationPreparation
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadOperationSettlement
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadPostCoreOperationRecovery
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadPostCoreRecovery
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadTransferAdmission
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadTransferPreparation
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadUserRequests
import moe.ouom.neriplayer.core.download.manager.runtime.GlobalDownloadManagerNetworkPolicyPort
import moe.ouom.neriplayer.core.download.manager.runtime.GlobalDownloadManagerTransferAdmissionPort
import moe.ouom.neriplayer.core.player.download.wiring.AudioDownloadCollaborators

internal fun buildDownloadExistingAudio(
    audio: AudioDownloadCollaborators,
    catalogPlayback: DownloadCatalogPlayback
): DownloadExistingAudio =
    DownloadExistingAudio(
        catalogPlayback = catalogPlayback,
        catalogPublication = GlobalDownloadManager.catalogPublication,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        downloadRuntime = GlobalDownloadManager.downloadRuntime,
        downloadedAudioMetadataStore = GlobalDownloadManager.downloadedAudioMetadataStore,
        downloadedSongBuilder = GlobalDownloadManager.downloadedSongBuilder,
        downloadedSongCatalog = GlobalDownloadManager.downloadedSongCatalog,
        audioOperations = audio.operationRegistry,
        audioSidecars = audio.sidecars
    )

internal fun buildDownloadTaskCancellation(
    audio: AudioDownloadCollaborators,
    catalogArtifacts: DownloadCatalogArtifacts,
    clearCoordinator: DownloadClearCoordinator,
    commitArtifacts: DownloadCommitArtifacts
): DownloadTaskCancellation =
    DownloadTaskCancellation(
        batchPresentation = GlobalDownloadManager.batchPresentation,
        cancellationRecovery = GlobalDownloadManager.cancellationRecovery,
        catalogArtifacts = catalogArtifacts,
        clearCoordinator = clearCoordinator,
        commitArtifacts = commitArtifacts,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        downloadRuntime = GlobalDownloadManager.downloadRuntime,
        downloadedSongDeletes = GlobalDownloadManager.downloadedSongDeletes,
        requestGenerationTracker = GlobalDownloadManager.requestGenerationTracker,
        scheduling = GlobalDownloadManager.scheduling,
        scope = GlobalDownloadManager.scope,
        taskStore = GlobalDownloadManager.taskStore,
        audioCancellation = audio.cancellation,
        audioOperations = audio.operationRegistry
    )

internal class DownloadRuntimeDependencies(
    audio: AudioDownloadCollaborators,
    val downloadOptimisticCatalogEntry: DownloadOptimisticCatalogEntry
) {
    val downloadRecoveryCandidates = DownloadRecoveryCandidates(GlobalDownloadManager.downloadTasks)
    val downloadTaskPresentationUpdates = DownloadTaskPresentationUpdates(
        batchPresentation = GlobalDownloadManager.batchPresentation,
        batchPresentations = GlobalDownloadManager.batchPresentations,
        progressController = GlobalDownloadManager.progressController,
        taskStore = GlobalDownloadManager.taskStore
    )

    val downloadInvalidCoreRecovery = DownloadInvalidCoreRecovery(
        downloadedAudioMetadataStore = GlobalDownloadManager.downloadedAudioMetadataStore,
        downloadedSongDeletes = GlobalDownloadManager.downloadedSongDeletes,
        scheduling = GlobalDownloadManager.scheduling,
        downloadTaskPresentationUpdates = downloadTaskPresentationUpdates
    )

    val downloadCoreAudioLookup = DownloadCoreAudioLookup(
        downloadRuntime = GlobalDownloadManager.downloadRuntime,
        downloadedAudioMetadataStore = GlobalDownloadManager.downloadedAudioMetadataStore,
        downloadedSongCatalog = GlobalDownloadManager.downloadedSongCatalog,
        scheduling = GlobalDownloadManager.scheduling,
        completedAudioReferences = audio.completedAudioReferenceRegistry,
        downloadInvalidCoreRecovery = downloadInvalidCoreRecovery
    )
}

internal class GlobalDownloadManagerRuntimeWiring(
    audio: AudioDownloadCollaborators,
    dependencies: DownloadRuntimeDependencies,
    val downloadExistingAudio: DownloadExistingAudio = buildDownloadExistingAudio(audio, GlobalDownloadManager.catalogPlayback),
    private val downloadTaskCancellation: DownloadTaskCancellation = buildDownloadTaskCancellation(
        audio, GlobalDownloadManager.catalogArtifacts, GlobalDownloadManager.clearCoordinator, GlobalDownloadManager.commitArtifacts
    )
) {
    private val downloadOptimisticCatalogEntry = dependencies.downloadOptimisticCatalogEntry
    private val downloadTaskPresentationUpdates = dependencies.downloadTaskPresentationUpdates
    private val downloadInvalidCoreRecovery = dependencies.downloadInvalidCoreRecovery
    private val downloadCoreAudioLookup = dependencies.downloadCoreAudioLookup
    val downloadArtifactRecovery = DownloadArtifactRecovery(
        admission = GlobalDownloadManager.admission,
        catalogPublication = GlobalDownloadManager.catalogPublication,
        downloadAdmissionGate = GlobalDownloadManager.downloadAdmissionGate,
        downloadRuntime = GlobalDownloadManager.downloadRuntime,
        downloadedAudioMetadataStore = GlobalDownloadManager.downloadedAudioMetadataStore,
        finalization = GlobalDownloadManager.finalization,
        finalizedPublication = GlobalDownloadManager.finalizedPublication,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        recoveryLease = GlobalDownloadManager.recoveryLease,
        scope = GlobalDownloadManager.scope,
        startupRecoveryState = GlobalDownloadManager.startupRecoveryState,
        downloadOptimisticCatalogEntry = downloadOptimisticCatalogEntry,
        downloadExistingAudio = downloadExistingAudio
    )

    val downloadTaskClearConvergence = DownloadTaskClearConvergence(
        clearCoordinator = GlobalDownloadManager.clearCoordinator,
        clearFence = GlobalDownloadManager.clearFence,
        clearProgress = GlobalDownloadManager.clearProgress,
        clearRecovery = GlobalDownloadManager.clearRecovery,
        downloadAdmissionGate = GlobalDownloadManager.downloadAdmissionGate,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        downloadClear = GlobalDownloadManager.downloadClear,
        taskStore = GlobalDownloadManager.taskStore,
        audioCancellation = audio.cancellation,
        downloadTaskCancellation = downloadTaskCancellation
    )

    val downloadBatchHostScheduling = DownloadBatchHostScheduling(
        admission = GlobalDownloadManager.admission,
        batchPresentations = GlobalDownloadManager.batchPresentations,
        catalogArtifacts = GlobalDownloadManager.catalogArtifacts,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        executionState = GlobalDownloadManager.executionState,
        networkPolicy = GlobalDownloadManager.networkPolicy,
        scheduling = GlobalDownloadManager.scheduling,
        scope = GlobalDownloadManager.scope,
        taskStore = GlobalDownloadManager.taskStore,
        downloadTaskPresentationUpdates = downloadTaskPresentationUpdates
    )

    val downloadBatchFinalizationLookup = DownloadBatchFinalizationLookup(
        catalogPublication = GlobalDownloadManager.catalogPublication,
        downloadedAudioMetadataStore = GlobalDownloadManager.downloadedAudioMetadataStore,
        downloadedSongCatalog = GlobalDownloadManager.downloadedSongCatalog,
        downloadedSongCatalogStore = GlobalDownloadManager.downloadedSongCatalogStore,
        scheduling = GlobalDownloadManager.scheduling,
        downloadCoreAudioLookup = downloadCoreAudioLookup
    )

    val downloadPostCoreOperationRecovery = DownloadPostCoreOperationRecovery(
        admission = GlobalDownloadManager.admission,
        assetEnrichmentCoordinator = GlobalDownloadManager.assetEnrichmentCoordinator,
        batchPresentation = GlobalDownloadManager.batchPresentation,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        downloadRuntime = GlobalDownloadManager.downloadRuntime,
        executionState = GlobalDownloadManager.executionState,
        finalization = GlobalDownloadManager.finalization,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        networkPolicy = GlobalDownloadManager.networkPolicy,
        recoveryLease = GlobalDownloadManager.recoveryLease,
        taskStore = GlobalDownloadManager.taskStore,
        audioCancellation = audio.cancellation,
        audioOperations = audio.operationRegistry,
        downloadTaskPresentationUpdates = downloadTaskPresentationUpdates,
        downloadBatchFinalizationLookup = downloadBatchFinalizationLookup,
        downloadInvalidCoreRecovery = downloadInvalidCoreRecovery
    )

    val downloadPostCoreRecovery = DownloadPostCoreRecovery(
        admission = GlobalDownloadManager.admission,
        assetEnrichmentCoordinator = GlobalDownloadManager.assetEnrichmentCoordinator,
        executionState = GlobalDownloadManager.executionState,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        networkPolicy = GlobalDownloadManager.networkPolicy,
        downloadPostCoreOperationRecovery = downloadPostCoreOperationRecovery,
        downloadTaskPresentationUpdates = downloadTaskPresentationUpdates
    )

    val downloadTaskClear = DownloadTaskClear(
        batchPresentations = GlobalDownloadManager.batchPresentations,
        catalogPublication = GlobalDownloadManager.catalogPublication,
        clearCoordinator = GlobalDownloadManager.clearCoordinator,
        clearFence = GlobalDownloadManager.clearFence,
        clearProgress = GlobalDownloadManager.clearProgress,
        clearRecovery = GlobalDownloadManager.clearRecovery,
        downloadAdmissionGate = GlobalDownloadManager.downloadAdmissionGate,
        downloadClear = GlobalDownloadManager.downloadClear,
        networkPolicy = GlobalDownloadManager.networkPolicy,
        progressCheckpoints = GlobalDownloadManager.progressCheckpoints,
        scheduling = GlobalDownloadManager.scheduling,
        scope = GlobalDownloadManager.scope,
        taskStore = GlobalDownloadManager.taskStore,
        downloadTaskClearConvergence = downloadTaskClearConvergence
    )

    val downloadBatchRecovery = DownloadBatchRecovery(
        admission = GlobalDownloadManager.admission,
        batchPresentation = GlobalDownloadManager.batchPresentation,
        batchRequests = GlobalDownloadManager.batchRequests,
        catalogArtifacts = GlobalDownloadManager.catalogArtifacts,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        downloadRuntime = GlobalDownloadManager.downloadRuntime,
        executionState = GlobalDownloadManager.executionState,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        requestGenerationTracker = GlobalDownloadManager.requestGenerationTracker,
        taskStore = GlobalDownloadManager.taskStore,
        audioOperations = audio.operationRegistry,
        downloadTransferAdmissionPort = GlobalDownloadManagerTransferAdmissionPort,
        downloadExistingAudio = downloadExistingAudio,
        downloadOptimisticCatalogEntry = downloadOptimisticCatalogEntry,
        downloadBatchHostScheduling = downloadBatchHostScheduling,
        downloadTaskPresentationUpdates = downloadTaskPresentationUpdates
    )

    val downloadBatchArtifactPreparation = DownloadBatchArtifactPreparation(
        admission = GlobalDownloadManager.admission,
        batchPresentation = GlobalDownloadManager.batchPresentation,
        catalogArtifacts = GlobalDownloadManager.catalogArtifacts,
        downloadedAudioMetadataStore = GlobalDownloadManager.downloadedAudioMetadataStore,
        finalization = GlobalDownloadManager.finalization,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        requestGenerationTracker = GlobalDownloadManager.requestGenerationTracker,
        taskStore = GlobalDownloadManager.taskStore,
        downloadBatchRecovery = downloadBatchRecovery,
        downloadExistingAudio = downloadExistingAudio,
        downloadBatchFinalizationLookup = downloadBatchFinalizationLookup,
        downloadPostCoreOperationRecovery = downloadPostCoreOperationRecovery
    )

    val downloadBatchPreparation = DownloadBatchPreparation(
        admission = GlobalDownloadManager.admission,
        batchPresentation = GlobalDownloadManager.batchPresentation,
        batchPresentations = GlobalDownloadManager.batchPresentations,
        batchRequests = GlobalDownloadManager.batchRequests,
        catalogPublication = GlobalDownloadManager.catalogPublication,
        downloadRuntime = GlobalDownloadManager.downloadRuntime,
        executionState = GlobalDownloadManager.executionState,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        networkPolicy = GlobalDownloadManager.networkPolicy,
        requestGenerationTracker = GlobalDownloadManager.requestGenerationTracker,
        taskStore = GlobalDownloadManager.taskStore,
        downloadBatchRecovery = downloadBatchRecovery,
        downloadBatchHostScheduling = downloadBatchHostScheduling,
        downloadNetworkPolicyPort = GlobalDownloadManagerNetworkPolicyPort,
        downloadBatchArtifactPreparation = downloadBatchArtifactPreparation
    )

    val downloadBatchStartup = DownloadBatchStartup(
        batchDownloadStartupGate = BatchDownloadStartupGate(),
        admission = GlobalDownloadManager.admission,
        batchPresentation = GlobalDownloadManager.batchPresentation,
        batchPresentations = GlobalDownloadManager.batchPresentations,
        batchRequests = GlobalDownloadManager.batchRequests,
        cancellationRecovery = GlobalDownloadManager.cancellationRecovery,
        catalogDeletion = GlobalDownloadManager.catalogDeletion,
        catalogPublication = GlobalDownloadManager.catalogPublication,
        deleteWaitingTasks = GlobalDownloadManager.deleteWaitingTasks,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        networkPolicy = GlobalDownloadManager.networkPolicy,
        scheduling = GlobalDownloadManager.scheduling,
        scope = GlobalDownloadManager.scope,
        taskStore = GlobalDownloadManager.taskStore,
        downloadBatchHostScheduling = downloadBatchHostScheduling,
        downloadBatchFinalizationLookup = downloadBatchFinalizationLookup,
        downloadBatchPreparation = downloadBatchPreparation
    )

    val downloadPendingRecovery = DownloadPendingRecovery(
        admission = GlobalDownloadManager.admission,
        batchPresentation = GlobalDownloadManager.batchPresentation,
        batchRequests = GlobalDownloadManager.batchRequests,
        downloadAdmissionGate = GlobalDownloadManager.downloadAdmissionGate,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        scheduling = GlobalDownloadManager.scheduling,
        startupRecoveryState = GlobalDownloadManager.startupRecoveryState,
        taskStore = GlobalDownloadManager.taskStore,
        downloadBatchHostScheduling = downloadBatchHostScheduling,
        downloadBatchStartup = downloadBatchStartup,
        downloadBatchFinalizationLookup = downloadBatchFinalizationLookup
    )

    val downloadNetworkPolicy = DownloadNetworkPolicy(
        admission = GlobalDownloadManager.admission,
        batchRequests = GlobalDownloadManager.batchRequests,
        networkPolicy = GlobalDownloadManager.networkPolicy,
        networkPolicyPause = GlobalDownloadManager.networkPolicyPause,
        requestGenerationTracker = GlobalDownloadManager.requestGenerationTracker,
        taskStore = GlobalDownloadManager.taskStore,
        audioCancellation = audio.cancellation,
        audioNetworkRecovery = audio.networkRecovery,
        downloadTaskPresentationUpdates = downloadTaskPresentationUpdates,
        downloadRecoveryTriggersPort = GlobalDownloadManagerRecoveryTriggersPort,
        downloadPendingRecovery = downloadPendingRecovery
    )

    val downloadStartupStateRestore = DownloadStartupStateRestore(
        admission = GlobalDownloadManager.admission,
        batchMemberStallSettlement = BatchMemberStallSettlement(
            DownloadBatchMemberSettlement(
                GlobalDownloadManager.batchPresentations, GlobalDownloadManager.taskStore, GlobalDownloadManager.batchPresentation
            )
        ),
        batchPresentation = GlobalDownloadManager.batchPresentation,
        batchPresentations = GlobalDownloadManager.batchPresentations,
        catalogPublication = GlobalDownloadManager.catalogPublication,
        commitArtifacts = GlobalDownloadManager.commitArtifacts,
        downloadAdmissionGate = GlobalDownloadManager.downloadAdmissionGate,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        progressCheckpoints = GlobalDownloadManager.progressCheckpoints,
        scope = GlobalDownloadManager.scope,
        startupRecoveryState = GlobalDownloadManager.startupRecoveryState,
        taskStore = GlobalDownloadManager.taskStore,
        audioCancellation = audio.cancellation,
        audioNetworkRecovery = audio.networkRecovery,
        downloadNetworkPolicy = downloadNetworkPolicy,
        downloadPendingRecovery = downloadPendingRecovery,
        downloadRecoveryCandidates = dependencies.downloadRecoveryCandidates
    )

    val downloadMigrationRecovery = DownloadMigrationRecovery(
        admission = GlobalDownloadManager.admission,
        catalogScan = GlobalDownloadManager.catalogScan,
        downloadAdmissionGate = GlobalDownloadManager.downloadAdmissionGate,
        downloadedSongCatalog = GlobalDownloadManager.downloadedSongCatalog,
        downloadedSongDeletes = GlobalDownloadManager.downloadedSongDeletes,
        legacyPreviewClipRecovery = GlobalDownloadManager.legacyPreviewClipRecovery,
        startupRecoveryState = GlobalDownloadManager.startupRecoveryState,
        downloadArtifactRecovery = downloadArtifactRecovery,
        downloadStartupStateRestore = downloadStartupStateRestore
    )

    val downloadStartup = DownloadStartup(
        activeDownloadOperationsFlow = GlobalDownloadManager.activeDownloadOperationsFlow,
        admission = GlobalDownloadManager.admission,
        batchDownloadProgressFlow = GlobalDownloadManager.batchDownloadProgressFlow,
        catalogPublication = GlobalDownloadManager.catalogPublication,
        catalogScan = GlobalDownloadManager.catalogScan,
        clearRecovery = GlobalDownloadManager.clearRecovery,
        commitArtifacts = GlobalDownloadManager.commitArtifacts,
        downloadAdmissionGate = GlobalDownloadManager.downloadAdmissionGate,
        downloadedSongDeletes = GlobalDownloadManager.downloadedSongDeletes,
        legacyPreviewClipRecovery = GlobalDownloadManager.legacyPreviewClipRecovery,
        progressController = GlobalDownloadManager.progressController,
        scheduling = GlobalDownloadManager.scheduling,
        scope = GlobalDownloadManager.scope,
        startupRecoveryState = GlobalDownloadManager.startupRecoveryState,
        audioNetworkRecovery = audio.networkRecovery,
        downloadStartupStateRestore = downloadStartupStateRestore,
        downloadTaskClear = downloadTaskClear,
        downloadArtifactRecovery = downloadArtifactRecovery
    )

    val downloadTransferAdmission = DownloadTransferAdmission(
        admission = GlobalDownloadManager.admission,
        assetEnrichmentCoordinator = GlobalDownloadManager.assetEnrichmentCoordinator,
        downloadAdmissionGate = GlobalDownloadManager.downloadAdmissionGate,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        executionState = GlobalDownloadManager.executionState,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        networkPolicy = GlobalDownloadManager.networkPolicy,
        requestGenerationTracker = GlobalDownloadManager.requestGenerationTracker,
        taskStore = GlobalDownloadManager.taskStore,
        audioCancellation = audio.cancellation,
        audioNetworkRecovery = audio.networkRecovery,
        audioTransferPermits = audio.transferPermitRegistry,
        downloadNetworkPolicy = downloadNetworkPolicy
    )

    val downloadOperationPreparation = DownloadOperationPreparation(
        admission = GlobalDownloadManager.admission,
        batchRequests = GlobalDownloadManager.batchRequests,
        catalogArtifacts = GlobalDownloadManager.catalogArtifacts,
        executionState = GlobalDownloadManager.executionState,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        requestGenerationTracker = GlobalDownloadManager.requestGenerationTracker,
        scheduling = GlobalDownloadManager.scheduling,
        taskStore = GlobalDownloadManager.taskStore,
        downloadTransferAdmission = downloadTransferAdmission,
        downloadTaskPresentationUpdates = downloadTaskPresentationUpdates
    )

    val downloadTransferPreparation = DownloadTransferPreparation(
        batchRequests = GlobalDownloadManager.batchRequests,
        catalogArtifacts = GlobalDownloadManager.catalogArtifacts,
        catalogPublication = GlobalDownloadManager.catalogPublication,
        commitArtifacts = GlobalDownloadManager.commitArtifacts,
        downloadAdmissionGate = GlobalDownloadManager.downloadAdmissionGate,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        downloadRuntime = GlobalDownloadManager.downloadRuntime,
        downloadedAudioMetadataStore = GlobalDownloadManager.downloadedAudioMetadataStore,
        executionState = GlobalDownloadManager.executionState,
        finalization = GlobalDownloadManager.finalization,
        requestGenerationTracker = GlobalDownloadManager.requestGenerationTracker,
        taskStore = GlobalDownloadManager.taskStore,
        audioOperations = audio.operationRegistry,
        downloadExistingAudio = downloadExistingAudio,
        downloadTaskPresentationUpdates = downloadTaskPresentationUpdates,
        downloadBatchFinalizationLookup = downloadBatchFinalizationLookup,
        downloadOptimisticCatalogEntry = downloadOptimisticCatalogEntry,
        downloadTransferAdmission = downloadTransferAdmission,
        downloadNetworkPolicy = downloadNetworkPolicy
    )

    val downloadUserRequests = DownloadUserRequests(
        admission = GlobalDownloadManager.admission,
        cancellationRecovery = GlobalDownloadManager.cancellationRecovery,
        catalogDeletion = GlobalDownloadManager.catalogDeletion,
        deleteWaitingTasks = GlobalDownloadManager.deleteWaitingTasks,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        scheduling = GlobalDownloadManager.scheduling,
        scope = GlobalDownloadManager.scope,
        taskStore = GlobalDownloadManager.taskStore,
        downloadTransferAdmission = downloadTransferAdmission,
        downloadPostCoreOperationRecovery = downloadPostCoreOperationRecovery,
        downloadBatchHostScheduling = downloadBatchHostScheduling,
        downloadTaskPresentationUpdates = downloadTaskPresentationUpdates,
        downloadBatchStartup = downloadBatchStartup
    )

    val downloadTaskInteraction = DownloadTaskInteraction(
        downloadAdmissionGate = GlobalDownloadManager.downloadAdmissionGate,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        downloadRuntime = GlobalDownloadManager.downloadRuntime,
        scope = GlobalDownloadManager.scope,
        taskStore = GlobalDownloadManager.taskStore,
        downloadUserRequests = downloadUserRequests
    )

    val downloadRecoveryTriggers = DownloadRecoveryTriggers(
        admission = GlobalDownloadManager.admission,
        batchPresentation = GlobalDownloadManager.batchPresentation,
        batchPresentations = GlobalDownloadManager.batchPresentations,
        downloadAdmissionGate = GlobalDownloadManager.downloadAdmissionGate,
        networkPolicy = GlobalDownloadManager.networkPolicy,
        scheduling = GlobalDownloadManager.scheduling,
        scope = GlobalDownloadManager.scope,
        startupRecoveryState = GlobalDownloadManager.startupRecoveryState,
        taskStore = GlobalDownloadManager.taskStore,
        audioNetworkRecovery = audio.networkRecovery,
        downloadArtifactRecovery = downloadArtifactRecovery,
        downloadPendingRecovery = downloadPendingRecovery,
        downloadInteractionPort = GlobalDownloadManagerInteractionPort,
        downloadNetworkPolicy = downloadNetworkPolicy,
        downloadRecoveryCandidates = dependencies.downloadRecoveryCandidates
    )

    val downloadInteraction = DownloadInteraction(
        admission = GlobalDownloadManager.admission,
        batchPresentation = GlobalDownloadManager.batchPresentation,
        downloadAdmissionGate = GlobalDownloadManager.downloadAdmissionGate,
        networkPolicy = GlobalDownloadManager.networkPolicy,
        networkPolicyPause = GlobalDownloadManager.networkPolicyPause,
        scheduling = GlobalDownloadManager.scheduling,
        scope = GlobalDownloadManager.scope,
        startupRecoveryState = GlobalDownloadManager.startupRecoveryState,
        audioNetworkRecovery = audio.networkRecovery,
        downloadNetworkPolicy = downloadNetworkPolicy,
        downloadRecoveryTriggers = downloadRecoveryTriggers,
        downloadStartupStateRestore = downloadStartupStateRestore,
        downloadArtifactRecovery = downloadArtifactRecovery,
        downloadPendingRecovery = downloadPendingRecovery,
        downloadRecoveryCandidates = dependencies.downloadRecoveryCandidates
    )

    val downloadOperationSettlement = DownloadOperationSettlement(
        batchRequests = GlobalDownloadManager.batchRequests,
        catalogArtifacts = GlobalDownloadManager.catalogArtifacts,
        corePublicationRecovery = GlobalDownloadManager.corePublicationRecovery,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        executionState = GlobalDownloadManager.executionState,
        managedDownloadArtifactCoordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator,
        requestGenerationTracker = GlobalDownloadManager.requestGenerationTracker,
        scheduling = GlobalDownloadManager.scheduling,
        startupRecoveryState = GlobalDownloadManager.startupRecoveryState,
        taskStore = GlobalDownloadManager.taskStore,
        audioCancellation = audio.cancellation,
        audioOperations = audio.operationRegistry,
        audioProgressPublisher = audio.progressPublisher,
        downloadRecoveryTriggers = downloadRecoveryTriggers,
        downloadTaskPresentationUpdates = downloadTaskPresentationUpdates,
        downloadTaskClear = downloadTaskClear
    )

    val downloadConfirmedTransfer = DownloadConfirmedTransfer(
        admission = GlobalDownloadManager.admission,
        batchPresentation = GlobalDownloadManager.batchPresentation,
        catalogArtifacts = GlobalDownloadManager.catalogArtifacts,
        downloadAdmissionGate = GlobalDownloadManager.downloadAdmissionGate,
        downloadCancellation = GlobalDownloadManager.downloadCancellation,
        downloadRuntime = GlobalDownloadManager.downloadRuntime,
        finalization = GlobalDownloadManager.finalization,
        progressCheckpoints = GlobalDownloadManager.progressCheckpoints,
        progressController = GlobalDownloadManager.progressController,
        requestGenerationTracker = GlobalDownloadManager.requestGenerationTracker,
        taskStore = GlobalDownloadManager.taskStore,
        audioProgress = audio.progressStore,
        audioSongExecution = audio.songExecution,
        downloadOperationPreparation = downloadOperationPreparation,
        downloadOperationSettlement = downloadOperationSettlement,
        downloadTransferPreparation = downloadTransferPreparation
    )

    val downloadExecution = DownloadExecution(
        admission = GlobalDownloadManager.admission,
        batchRequests = GlobalDownloadManager.batchRequests,
        catalogDeletion = GlobalDownloadManager.catalogDeletion,
        deleteWaitingTasks = GlobalDownloadManager.deleteWaitingTasks,
        downloadAdmissionGate = GlobalDownloadManager.downloadAdmissionGate,
        downloadRuntime = GlobalDownloadManager.downloadRuntime,
        taskStore = GlobalDownloadManager.taskStore,
        audioCancellation = audio.cancellation,
        audioOperations = audio.operationRegistry,
        downloadPostCoreOperationRecovery = downloadPostCoreOperationRecovery,
        downloadConfirmedTransfer = downloadConfirmedTransfer,
        downloadTransferAdmission = downloadTransferAdmission,
        downloadTaskPresentationUpdates = downloadTaskPresentationUpdates
    )

}
