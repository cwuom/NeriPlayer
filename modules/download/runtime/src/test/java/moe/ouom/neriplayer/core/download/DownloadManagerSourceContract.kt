package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.functionBody
import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.projectFile

private const val MANAGER_SOURCE_ROOT =
    "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/"

private class MovedDownloadWorkflow(val files: List<String>, val helpers: Set<String>)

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
    )
)

internal fun downloadManagerWorkflowBody(source: String, methodName: String): String {
    val workflow = movedDownloadWorkflows[methodName] ?: return functionBody(source, methodName)
    val implementation = workflow.files.joinToString("\n") { projectFile(MANAGER_SOURCE_ROOT + it).readText() }
    val helperCalls = Regex("\\b(?:${workflow.helpers.joinToString("|")})\\(")
    return expandDownloadWorkflow(functionBody(implementation, methodName), implementation, helperCalls)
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
