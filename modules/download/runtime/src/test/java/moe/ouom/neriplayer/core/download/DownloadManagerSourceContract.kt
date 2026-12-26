package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.functionBody
import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.projectFile

private const val MANAGER_SOURCE_ROOT =
    "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/"

private class MovedDownloadWorkflow(
    val files: List<String>,
    val helpers: Set<String> = emptySet()
)

private val movedDownloadWorkflows = mapOf(
    "completeCoreDownloadAndEnqueueEnrichment" to MovedDownloadWorkflow(
        files = listOf("commit/GlobalDownloadManagerCoreCommit.kt", "commit/GlobalDownloadManagerCoreCommitJournal.kt"),
        helpers = setOf(
            "grantCoreCommit",
            "commitCoreJournal",
            "persistCoreCommit",
            "prepareCoreAudio",
            "settleUnconfirmedCoreArtifact",
            "publishCoreArtifact",
            "onCoreEnrichmentTimeout",
            "enqueueCoreEnrichment",
            "registerCoreEnrichment",
            "abandonStaleEnrichmentRegistration",
            "projectCoreEnrichment",
        )
    ),
    "enqueueCoreEnrichment" to MovedDownloadWorkflow(
        files = listOf("commit/GlobalDownloadManagerCoreCommit.kt"),
        helpers = setOf("onCoreEnrichmentTimeout")
    ),
    "deferPendingCorePublication" to MovedDownloadWorkflow(
        files = listOf("commit/GlobalDownloadManagerCorePublicationRecovery.kt"),
        helpers = setOf(
            "recordPendingCoreArtifact",
        )
    ),
    "recoverCorePublicationAfterExecutionCancellation" to MovedDownloadWorkflow(
        files = listOf("commit/GlobalDownloadManagerCorePublicationRecovery.kt"),
        helpers = setOf(
            "recoverPendingCoreMetadata",
            "promoteRecoveredCoreAudio",
            "settleCancelledCorePublication",
        )
    ),
    "schedulePostCoreEnrichmentRetry" to MovedDownloadWorkflow(
        files = listOf("commit/GlobalDownloadManagerCorePublicationRecovery.kt"),
        helpers = setOf(
            "scheduleAdmittedCoreRetry",
        )
    ),
    "settlePostCoreEnrichmentFailure" to MovedDownloadWorkflow(
        files = listOf("commit/GlobalDownloadManagerCorePublicationRecovery.kt"),
        helpers = setOf(
            "recordServerEnrichmentRetry",
        )
    ),
    "enrichCoreCommittedDownload" to MovedDownloadWorkflow(
        files = listOf("commit/GlobalDownloadManagerEnrichment.kt"),
        helpers = setOf(
            "promoteEnrichmentAudio",
            "publishEnrichedAudio",
            "recordEnrichmentStarted",
            "downloadEnrichmentSidecars",
            "writeFinalEnrichmentMetadata",
            "recoverCancelledEnrichment",
            "recoverFailedEnrichment",
        )
    ),
    "publishFinalizedDownload" to MovedDownloadWorkflow(
        files = listOf("commit/GlobalDownloadManagerFinalizedPublication.kt"),
        helpers = setOf(
            "commitFinalizedDownloadPublication",
        )
    ),
    "finalizeCompletedDownload" to MovedDownloadWorkflow(
        files = listOf("commit/GlobalDownloadManagerFinalization.kt"),
        helpers = setOf(
            "recoverMissingFinalizationAudio",
            "resolveFinalizationAudio",
            "commitFinalizationAudio",
        )
    ),
    "deleteDownloadedSongsOnIo" to MovedDownloadWorkflow(
        files = listOf("catalog/delete/GlobalDownloadManagerCatalogDelete.kt"),
        helpers = setOf(
            "prepareDownloadedSongDeletion",
            "verifyFullLibraryDeletion",
            "deleteAndVerifyReferences",
            "buildFullLibraryDeletionPlan",
            "resolvePhysicalDeletionResult",
            "removeDeleteArtifactRecords",
            "settleCatalogAfterPhysicalDeletion",
            "reportPhysicalDeleteResult",
        )
    ),
    "persistDownloadWaitingForDeleteCleanup" to MovedDownloadWorkflow(
        files = listOf("catalog/delete/GlobalDownloadManagerDeleteWaitingTasks.kt"),
        helpers = setOf(
            "prepareDeleteWaitingAdmission",
            "restoreDeleteWaitingTaskCards",
        )
    ),
    "reloadDownloadedSongs" to MovedDownloadWorkflow(
        files = listOf("catalog/metadata/GlobalDownloadManagerCatalogScan.kt"),
        helpers = setOf(
            "preserveIncompleteCatalogScan",
            "confirmEmptyScannedCatalog",
            "publishReloadedCatalogLocked",
        )
    ),
    "syncDownloadedSongMetadataNow" to MovedDownloadWorkflow(
        files = listOf("catalog/metadata/GlobalDownloadManagerCatalogMetadata.kt"),
        helpers = setOf(
            "publishSynchronizedDownloadMetadata",
        )
    ),
    "playDownloadedSong" to MovedDownloadWorkflow(
        files = listOf("catalog/playback/GlobalDownloadManagerCatalogPlayback.kt"),
        helpers = setOf(
            "hydratePlayingDownload",
        )
    ),
    "cancelDownloadTaskDurably" to MovedDownloadWorkflow(
        files = listOf("batch/GlobalDownloadManagerCancellation.kt"),
        helpers = setOf("settleCancellationWithoutTask")
    ),
    "cancelDownloadTasksDurably" to MovedDownloadWorkflow(
        files = listOf("batch/GlobalDownloadManagerCancellation.kt")
    ),
    "claimAndPrepareBatchArtifact" to MovedDownloadWorkflow(
        files = listOf("batch/GlobalDownloadManagerBatchRecovery.kt"),
        helpers = setOf(
            "claimBatchArtifactWithLatestRequest",
            "settlePreparedBatchArtifactClaim",
        )
    ),
    "convergeTaskClearLoop" to MovedDownloadWorkflow(
        files = listOf("batch/clear/DownloadTaskClearConvergence.kt")
    ),
    "deferDownloadOperationExecutionForNetworkPolicyIfNeeded" to MovedDownloadWorkflow(
        files = listOf("runtime/DownloadTransferAdmission.kt"),
        helpers = setOf("persistOperationNetworkWait")
    ),
    "deferPendingDownloadRecoveryForNetworkPolicyIfNeeded" to MovedDownloadWorkflow(
        files = listOf("runtime/GlobalDownloadManagerNetwork.kt"),
        helpers = setOf(
            "prepareNetworkPolicyRecovery",
            "applyStartupRecoveryNetworkPolicy",
        )
    ),
    "deferRetryableDownloadFailure" to MovedDownloadWorkflow(
        files = listOf("runtime/DownloadOperationSettlement.kt"),
        helpers = setOf("persistRetryableDownloadFailure")
    ),
    "executeDownloadOperation" to MovedDownloadWorkflow(
        files = listOf("facade/GlobalDownloadManagerFacadeExecution.kt"),
        helpers = setOf(
            "recoverExecutionPostCoreIfPresent",
            "admitPersistedDownloadOperation",
        )
    ),
    "executeTaskClear" to MovedDownloadWorkflow(
        files = listOf("batch/clear/DownloadTaskClear.kt")
    ),
    "executionResultForOperation" to MovedDownloadWorkflow(
        files = listOf("runtime/DownloadPostCoreOperationRecovery.kt")
    ),
    "findClaimableBatchDownloadSongs" to MovedDownloadWorkflow(
        files = listOf("batch/prepare/DownloadBatchPreparation.kt")
    ),
    "findFastCachedDownloadedSong" to MovedDownloadWorkflow(
        files = listOf("runtime/GlobalDownloadManagerPlayback.kt"),
        helpers = setOf("reconcileRejectedFastDownloadedSong")
    ),
    "findPendingAudioForFinalization" to MovedDownloadWorkflow(
        files = listOf("batch/recovery/DownloadBatchFinalizationLookup.kt"),
        helpers = setOf("collectNamedFinalizationCandidates")
    ),
    "initialize" to MovedDownloadWorkflow(
        files = listOf("facade/GlobalDownloadManagerFacadeBootstrap.kt"),
        helpers = setOf(
            "runStartupRecoveryAttempt",
            "resumePersistedClearAtStartup",
            "restoreStartupDownloadExecution",
            "recoverAndScanStartupCatalog",
        )
    ),
    "observeStorageStartupRecovery" to MovedDownloadWorkflow(
        files = listOf("recovery/DownloadStartupStateRestore.kt")
    ),
    "onWifiBoundDownloadNetworkRestored" to MovedDownloadWorkflow(
        files = listOf("facade/DownloadRecoveryTriggers.kt")
    ),
    "prepareAndScheduleBatchDownloadSession" to MovedDownloadWorkflow(
        files = listOf("batch/prepare/DownloadBatchPreparation.kt"),
        helpers = setOf(
            "prepareBatchSessionArtifactClaims",
            "prepareClaimableBatchWindow",
            "schedulePreparedBatchSession",
        )
    ),
    "prepareBatchDownloadSongAdmitted" to MovedDownloadWorkflow(
        files = listOf("batch/prepare/DownloadBatchArtifactPreparation.kt"),
        helpers = setOf(
            "settleClaimedBatchArtifactIfPossible",
            "settlePreparedBatchAudioIfPresent",
        )
    ),
    "prepareBatchDownloadTasks" to MovedDownloadWorkflow(
        files = listOf("batch/prepare/DownloadBatchPreparation.kt")
    ),
    "prepareConfirmedDownload" to MovedDownloadWorkflow(
        files = listOf("runtime/GlobalDownloadManagerOperation.kt"),
        helpers = setOf(
            "canClaimConfirmedDownload",
            "claimConfirmedDownloadArtifact",
            "resolveConfirmedDownloadLease",
            "settleAlreadyClaimedDownload",
            "deferContendedDownloadLease",
            "releaseConfirmedLeaseForActiveTask",
            "releaseUnhandedConfirmedDownloadLease",
        )
    ),
    "prepareFinalizedPublicationArtifactLease" to MovedDownloadWorkflow(
        files = listOf("recovery/GlobalDownloadManagerRecovery.kt")
    ),
    "publishDownloadStage" to MovedDownloadWorkflow(
        files = listOf("facade/DownloadTaskPresentationUpdates.kt")
    ),
    "publishMobileDataDownloadInterruptionRequestIfNeeded" to MovedDownloadWorkflow(
        files = listOf("runtime/GlobalDownloadManagerNetwork.kt"),
        helpers = setOf("publishCurrentMobileDataInterruptionLocked")
    ),
    "reclaimOrphanedTransferLeaseIfSafe" to MovedDownloadWorkflow(
        files = listOf("runtime/DownloadTransferAdmission.kt"),
        helpers = setOf("hasLiveDownloadTransferLeaseOwner")
    ),
    "reconcilePendingDownloadsBeforeMigrationDetailed" to MovedDownloadWorkflow(
        files = listOf("facade/DownloadMigrationRecovery.kt"),
        helpers = setOf("recoverMigrationPendingAudio")
    ),
    "recoverInFlightDownloadOperations" to MovedDownloadWorkflow(
        files = listOf("batch/recovery/DownloadBatchHostScheduling.kt")
    ),
    "recoverPendingAudioWritesFromRoot" to MovedDownloadWorkflow(
        files = listOf("recovery/GlobalDownloadManagerRecovery.kt"),
        helpers = setOf(
            "readSourceArtifactRootKey",
            "cleanupCancelledSourcePendingAudio",
            "recoverPendingAudioWrite",
            "promoteSourcePendingAudioLocked",
            "publishRecoveredPendingAudioLocked",
        )
    ),
    "recoverPendingDownloadsForNetworkRestored" to MovedDownloadWorkflow(
        files = listOf("facade/DownloadRecoveryTriggers.kt")
    ),
    "recoverPendingResumableDownloadsLocked" to MovedDownloadWorkflow(
        files = listOf("recovery/DownloadPendingRecovery.kt"),
        helpers = setOf(
            "prepareResumableRecoveryPlan",
            "scheduleResumableRecovery",
        )
    ),
    "recoverPostCoreDownloadOperation" to MovedDownloadWorkflow(
        files = listOf("runtime/DownloadPostCoreOperationRecovery.kt"),
        helpers = setOf(
            "restorePostCoreRecoveryAttempt",
            "finalizeRecoveredPostCoreAudio",
        )
    ),
    "recoverPostCoreDownloadsForWorker" to MovedDownloadWorkflow(
        files = listOf("runtime/GlobalDownloadManagerPostCoreRecovery.kt"),
        helpers = setOf(
            "recoverPostCoreDownloadsWindow",
            "readPostCoreRecoveryWindowResult",
        )
    ),
    "recoverUnfinalizedPublishedAudioFromRoot" to MovedDownloadWorkflow(
        files = listOf("recovery/GlobalDownloadManagerRecovery.kt"),
        helpers = setOf("recoverUnfinalizedPublishedAudioLocked")
    ),
    "reopenMissingPostCoreArtifactForFreshTransfer" to MovedDownloadWorkflow(
        files = listOf("runtime/DownloadPostCoreOperationRecovery.kt")
    ),
    "repairFinalizedDownloadedCoversFromRoot" to MovedDownloadWorkflow(
        files = listOf("recovery/GlobalDownloadManagerRecovery.kt"),
        helpers = setOf("missingCoverCandidate", "repairFinalizedDownloadedCoverLocked")
    ),
    "repairPersistedPostCoreBatchCompletions" to MovedDownloadWorkflow(
        files = listOf("recovery/DownloadStartupStateRestore.kt")
    ),
    "requestAllDownloadTaskCancellation" to MovedDownloadWorkflow(
        files = listOf(
            "batch/clear/DownloadTaskClear.kt",
            "batch/clear/DownloadTaskClearConvergence.kt",
        ),
        helpers = setOf(
            "runTaskClear",
            "executeTaskClear",
            "prepareTaskClearPresentation",
            "ensureTaskClearFence",
            "beginTaskClearBatches",
            "captureTaskClearOwnership",
            "deferTaskClearOwnership",
            "detachCapturedTaskClear",
            "tryFastTaskClear",
            "convergeDurableTaskClear",
            "deferClearForRetry",
            "convergeTaskClearLoop",
            "captureTaskClearRoundTasks",
            "recordTaskClearRoundCancellation",
            "settleTaskClearRound",
            "handleUnsettledTaskClear",
            "purgeSettledTaskClear",
            "finalizeTaskClear",
            "finishTaskClearPresentation",
        )
    ),
    "requestDownloadTaskCancellation" to MovedDownloadWorkflow(
        files = listOf("batch/GlobalDownloadManagerCancellation.kt")
    ),
    "requestStorageExhaustionCancellation" to MovedDownloadWorkflow(
        files = listOf("runtime/DownloadOperationSettlement.kt")
    ),
    "resolveCoreRecoveryAudioCandidate" to MovedDownloadWorkflow(
        files = listOf("recovery/GlobalDownloadManagerRecoverySnapshot.kt"),
        helpers = setOf(
            "collectInitialCoreRecoveryAudio",
            "addFormalCoreRecoveryCandidates",
            "addPendingRecoveryCandidates",
            "metadataCandidates",
            "collectCoreRecoveryMatches",
            "selectBestCoreRecoveryMatch",
        )
    ),
    "resolvePendingDownloadRecoveryPlan" to MovedDownloadWorkflow(
        files = listOf("recovery/DownloadPendingRecovery.kt"),
        helpers = setOf("readDurableRecoveryEntriesBySong", "classifyDownloadRecoveryCandidates")
    ),
    "restorePersistedDownloadProgress" to MovedDownloadWorkflow(
        files = listOf("recovery/DownloadStartupStateRestore.kt"),
        helpers = setOf(
            "selectLatestPersistedDownloadProgress",
            "buildRestoredDownloadProgresses",
            "restoreProgressBatchPresentation",
        )
    ),
    "resumeDownloadTask" to MovedDownloadWorkflow(
        files = listOf("facade/GlobalDownloadManagerFacadeRuntime.kt")
    ),
    "runBatchDownloadSession" to MovedDownloadWorkflow(
        files = listOf("batch/prepare/DownloadBatchPreparation.kt")
    ),
    "runCancellationConvergence" to MovedDownloadWorkflow(
        files = listOf("batch/GlobalDownloadManagerCancellation.kt"),
        helpers = setOf("settleCancellationConvergenceRound")
    ),
    "runStartupRecoveryAttempt" to MovedDownloadWorkflow(
        files = listOf("facade/GlobalDownloadManagerFacadeBootstrap.kt")
    ),
    "schedulePendingBatchDownload" to MovedDownloadWorkflow(
        files = listOf("batch/recovery/DownloadBatchHostScheduling.kt"),
        helpers = setOf(
            "canSchedulePreparedBatchRequest",
            "buildPreparedBatchExecutionRequest",
            "handOffPreparedBatchRequest",
        )
    ),
    "schedulePendingBatchDownloads" to MovedDownloadWorkflow(
        files = listOf("batch/recovery/DownloadBatchHostScheduling.kt")
    ),
    "scheduleUserDownload" to MovedDownloadWorkflow(
        files = listOf("runtime/GlobalDownloadManagerRequest.kt"),
        helpers = setOf(
            "prepareUserDownloadAdmission",
            "reuseInFlightUserDownload",
            "stageUserDownload",
            "enqueueUserDownload",
        )
    ),
    "settleUnavailableDownloadSourceFailure" to MovedDownloadWorkflow(
        files = listOf("runtime/DownloadOperationSettlement.kt"),
        helpers = setOf(
            "settleUnavailableDownloadArtifact",
            "persistUnavailableDownloadBatchFailure",
        )
    ),
    "settleUnfinishedDownloadArtifactLease" to MovedDownloadWorkflow(
        files = listOf("runtime/DownloadOperationSettlement.kt")
    ),
    "shouldRestartPostCoreOperationForFreshTransfer" to MovedDownloadWorkflow(
        files = listOf("facade/GlobalDownloadManagerFacadeExecution.kt")
    ),
    "stageAdmittedBatchSongs" to MovedDownloadWorkflow(
        files = listOf("batch/GlobalDownloadManagerBatchPrepare.kt")
    ),
    "startBatchDownload" to MovedDownloadWorkflow(
        files = listOf("batch/GlobalDownloadManagerBatchPrepare.kt"),
        helpers = setOf(
            "admitBatchDownloadStartup",
            "prepareBatchDownloadStartup",
            "preflightBatchDownloadStartup",
            "prepareDurableBatchSnapshot",
            "admitBatchQueueStaging",
            "stageAdmittedBatchSongs",
            "findAdmittedBatchCandidates",
            "findBatchStageCandidatesAfterCancellation",
            "settlePreviouslyCompletedBatchSongs",
            "stageNewBatchOperations",
            "scheduleStagedBatchOperations",
        )
    ),
    "startBatchDownloadConfirmed" to MovedDownloadWorkflow(
        files = listOf("batch/prepare/DownloadBatchPreparation.kt")
    ),
    "startDownloadConfirmed" to MovedDownloadWorkflow(
        files = listOf(
            "runtime/DownloadConfirmedTransfer.kt",
            "runtime/DownloadTransferPreparation.kt",
            "runtime/DownloadOperationSettlement.kt",
        ),
        helpers = setOf(
            "executePreparedConfirmedDownload",
            "settleBeforeConfirmedTransfer",
            "awaitPreviousDownloadCancellation",
            "recoverConfirmedDownloadFinalization",
            "requiresFreshTransfer",
            "settleSkippedLocalDownload",
            "settleCachedConfirmedDownload",
            "settleExistingConfirmedDownloadIfPresent",
            "admitConfirmedTransfer",
            "executeConfirmedTransfer",
            "restoreConfirmedTransferProgress",
            "transferConfirmedAudioIfCurrent",
            "settleDownloadWaitingForDirectoryMutation",
            "settleDownloadWaitingForHostAdmission",
            "settleDownloadWaitingForStorageSpace",
            "settleCancelledConfirmedDownload",
            "settleStaleConfirmedDownloadFailure",
            "settleConfirmedDownloadSourceUnavailable",
            "settleExitedConfirmedDownload",
        )
    ),
    "tryFinalizePreparedBatchArtifact" to MovedDownloadWorkflow(
        files = listOf("batch/prepare/DownloadBatchArtifactPreparation.kt"),
        helpers = setOf("settleFinalizedBatchArtifact")
    ),
    "updateTaskStatus" to MovedDownloadWorkflow(
        files = listOf("facade/DownloadTaskPresentationUpdates.kt")
    ),
    "validateExistingDownloadedAudio" to MovedDownloadWorkflow(
        files = listOf("runtime/GlobalDownloadManagerPlayback.kt"),
        helpers = setOf("validateUnfinalizedDownloadedAudio")
    ),
    "wakeDownloadExecutionPumpAfterCoreCommit" to MovedDownloadWorkflow(
        files = listOf("facade/DownloadRecoveryTriggers.kt")
    ),
)

internal fun downloadManagerWorkflowBody(source: String, methodName: String): String {
    val workflow = movedDownloadWorkflows[methodName.removeSuffix("Impl")]
        ?: return functionBody(source, methodName)
    val implementation = workflow.files.joinToString("\n") { projectFile(MANAGER_SOURCE_ROOT + it).readText() }
    val body = functionBody(implementation, methodName)
    if (workflow.helpers.isEmpty()) return body
    val helperCalls = Regex("\\b(?:${workflow.helpers.joinToString("|")})\\(")
    return expandDownloadWorkflow(body, implementation, helperCalls)
}

// 按调用位置展开抽取的方法，原有调用顺序与锁内外的断言仍检查实际实现
private fun expandDownloadWorkflow(body: String, implementation: String, calls: Regex): String {
    return buildString {
        var position = 0
        for (call in calls.findAll(body)) {
            if (call.range.first < position) continue
            val argumentEnd = downloadWorkflowCallEnd(body, call.range.last)
            append(body, position, argumentEnd)
            val helper = call.value.dropLast(1)
            append(expandDownloadWorkflow(functionBody(implementation, helper), implementation, calls))
            position = argumentEnd
        }
        append(body, position, body.length)
    }
}

private fun downloadWorkflowCallEnd(body: String, argumentStart: Int): Int {
    var depth = 0
    for (index in argumentStart until body.length) {
        when (body[index]) {
            '(' -> depth++
            ')' -> if (--depth == 0) return index + 1
        }
    }
    error("unterminated workflow call")
}
