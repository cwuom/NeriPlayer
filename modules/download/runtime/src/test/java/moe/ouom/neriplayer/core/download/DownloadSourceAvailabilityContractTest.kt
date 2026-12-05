package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.sourceFamilyFile
import moe.ouom.neriplayer.core.download.policy.shouldForceFreshStartStorageScan
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadSourceAvailabilityContractTest {

    @Test
    fun `batch fresh start reuses one storage snapshot while single download refreshes`() {
        assertFalse(shouldForceFreshStartStorageScan(isBatchOperation = true))
        assertTrue(shouldForceFreshStartStorageScan(isBatchOperation = false))
    }

    @Test
    fun `unavailable source persists terminal evidence before invalidating operation`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val startBody = downloadManagerWorkflowBody(source, "startDownloadConfirmed")
        val settlementBody = downloadManagerWorkflowBody(source, "settleUnavailableDownloadSourceFailure")
        val resultBody = downloadManagerWorkflowBody(source, "executionResultForOperation")
        val unfinishedLeaseBody = downloadManagerWorkflowBody(source, "settleUnfinishedDownloadArtifactLease")

        val retryableCatch = startBody.indexOf(
            "catch (error: RetryableDownloadFailureException)"
        )
        val unavailableCatch = startBody.indexOf(
            "catch (error: DownloadSourceUnavailableException)"
        )
        val genericCatch = startBody.indexOf("catch (error: Exception)", unavailableCatch + 1)
        val artifactIndex = settlementBody.indexOf("settleLeaseAnyRoot(")
        val batchIndex = settlementBody.indexOf("markBatchMembersForOperation(")
        val pendingQueueIndex = settlementBody.indexOf(
            "forgetPendingDownloadQueueEntriesForOperation("
        )
        val invalidIndex = settlementBody.indexOf("state = \"INVALID\"")

        assertTrue(retryableCatch >= 0)
        assertTrue(unavailableCatch > retryableCatch)
        assertTrue(genericCatch > unavailableCatch)
        val retryableBody = startBody.substring(retryableCatch, unavailableCatch)
        assertTrue(retryableBody.contains("deferRetryableDownloadFailure("))
        assertFalse(retryableBody.contains("settleUnavailableDownloadSourceFailure("))
        assertFalse(retryableBody.contains("forgetPendingDownloadQueueEntriesIfCurrent("))
        assertTrue(artifactIndex >= 0)
        assertTrue(batchIndex > artifactIndex)
        assertTrue(invalidIndex > batchIndex)
        assertTrue(pendingQueueIndex > invalidIndex)
        assertTrue(settlementBody.contains("DownloadBatchMemberTerminal.FAILED"))
        assertTrue(settlementBody.contains("DOWNLOAD_SOURCE_UNAVAILABLE_ERROR_CODE"))
        assertTrue(settlementBody.contains("reason = \"download_source_unavailable\""))
        assertTrue(resultBody.contains("\"INVALID\" -> return DownloadExecutionResult.MissingOperation"))
        assertTrue(unfinishedLeaseBody.contains("ManagedDownloadArtifactState.FAILED_RETRYABLE"))

        val settlementSource = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/runtime/" +
                "DownloadOperationSettlement.kt"
        ).readText()
        val settlementCaller = methodBody(settlementSource, "settleUnavailableDownloadSourceFailure")
        for (helper in listOf("settleUnavailableDownloadArtifact", "persistUnavailableDownloadBatchFailure")) {
            assertTrue(
                Regex("""if\s*\(!$helper\([^)]*\)\)\s*\{\s*return false""").containsMatchIn(settlementCaller)
            )
        }
    }

    @Test
    fun `confirmed download exits when preparation or final transfer admission rejects it`() {
        val runtime = "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/runtime/"
        val preparation = sourceFamilyFile(runtime + "GlobalDownloadManagerOperation.kt").readText()
        val transfer = sourceFamilyFile(runtime + "DownloadConfirmedTransfer.kt").readText()
        val prepareBody = methodBody(preparation, "prepareConfirmedDownload")
        val executorBody = methodBody(transfer, "executePreparedConfirmedDownload")
        val transferBody = methodBody(transfer, "executeConfirmedTransfer")

        assertTrue(
            Regex("""if\s*\(!canClaimConfirmedDownload\([^)]*\)\)\s*\{\s*return@admission""")
                .containsMatchIn(prepareBody)
        )
        assertTrue(
            Regex("""settleBeforeConfirmedTransfer\([^)]*\)\s*\?:\s*return@withSongExecutionLock""")
                .containsMatchIn(executorBody)
        )
        assertTrue(
            Regex("""if\s*\(!(?:\w+\.)?admitConfirmedTransfer\([^)]*\)\s*\)\s*return@withSongExecutionLock""")
                .containsMatchIn(executorBody)
        )
        val transferAttempt = transferBody.requireDirectSourceBlock(Regex("try"))
            .requireDirectSourceBlock(Regex("""val\s+transferredAudio\s*=\s*try"""))
        // 准入失效时仍需执行 finally，但不能进入任何收尾路径
        assertTrue(
            "rejected transfer must return from the function without finalizing",
            Regex("""\{\s*transferConfirmedAudioIfCurrent\([^()]*\)\s*\?:\s*return\s*}""")
                .matches(transferAttempt.directSourceCode())
        )
    }

    @Test
    fun `prepared transfer skips network work after an audio settlement`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/runtime/" +
                "DownloadTransferPreparation.kt"
        ).readText()
        val body = methodBody(source, "settleBeforeConfirmedTransfer")
        for (helper in listOf(
            "recoverConfirmedDownloadFinalization",
            "settleSkippedLocalDownload",
            "settleCachedConfirmedDownload"
        )) {
            assertTrue(Regex("""$helper\([^)]*\)\s*return null\s*}""").containsMatchIn(body))
        }
        assertTrue(Regex("""if\s*\(settleExistingConfirmedDownloadIfPresent\([^)]*\)\s*\)\s*return null""")
            .containsMatchIn(body))
    }

    @Test
    fun `retryable failure leaves the task unchanged when durable state does not persist`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/runtime/" +
                "DownloadOperationSettlement.kt"
        ).readText()
        val body = methodBody(source, "deferRetryableDownloadFailure")
        val failureExit = Regex(
            """val operationRetryPersisted\s*=\s*persistRetryableDownloadFailure\([^)]*\)\s*if\s*\(!operationRetryPersisted\)\s*return\b"""
        ).find(body)
        val statusUpdate = body.indexOf("updateTaskStatusImpl(")

        assertTrue(failureExit != null && statusUpdate > failureExit.range.last)
    }

    @Test
    fun `host admission exits for a settled post core result or a rejected persisted request`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/facade/" +
                "GlobalDownloadManagerFacadeExecution.kt"
        ).readText()
        val body = methodBody(source, "executeDownloadOperation")
        val postCoreExit = Regex(
            """recoverExecutionPostCoreIfPresent\([^)]*\)\?\.let\s*\{\s*return it\s*}"""
        ).find(body)
        val rejectIndex = body.indexOf("DownloadOperationAdmission.Rejected -> return persisted.result")

        assertTrue(postCoreExit != null && postCoreExit.range.last < body.indexOf("downloadAdmissionGate.awaitOpen()"))
        assertTrue(rejectIndex >= 0 && rejectIndex < body.indexOf("startDownloadConfirmed("))
    }

    @Test
    fun `user request and orphan transfer lease keep their admission exits`() {
        val runtime = "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/runtime/"
        val request = sourceFamilyFile(runtime + "GlobalDownloadManagerRequest.kt").readText()
        val admission = sourceFamilyFile(runtime + "DownloadTransferAdmission.kt").readText()
        val requestBody = methodBody(request, "scheduleUserDownload")
        val stagedBody = methodBody(request, "stageUserDownload")
        val reclaimBody = methodBody(admission, "reclaimOrphanedTransferLeaseIfSafe")

        assertTrue(
            Regex("""if\s*\(!prepareUserDownloadAdmission\([^)]*\)\)\s*\{\s*return@admission""")
                .containsMatchIn(requestBody)
        )
        assertTrue(
            Regex("""if\s*\(reuseInFlightUserDownload\([^)]*\)\s*\)\s*\{\s*return@admission""")
                .containsMatchIn(requestBody)
        )
        assertTrue(Regex("""return@admission\s+stageUserDownload\([^)]*\)\s*}""").containsMatchIn(requestBody))
        assertTrue(Regex("""return\s+enqueueUserDownload\([^)]*\)\s*}$""").containsMatchIn(stagedBody))
        assertTrue(
            Regex("""hasLiveDownloadTransferLeaseOwner\([^)]*\)\s*\?:\s*return artifactClaim""")
                .containsMatchIn(reclaimBody)
        )
        assertTrue(reclaimBody.contains("if (hasLiveOwner) return artifactClaim"))
    }

    @Test
    fun `missing operation result releases the host song mapping`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/execution/host/DownloadExecutionHostExecution.kt"
        ).readText()
        val resultBody = source.substringAfter("when (result) {")
            .substringBefore("if (clearBlockedResult)")
        val missingBody = resultBody.substringAfter("DownloadExecutionResult.MissingOperation -> {")
            .substringBefore('}')

        assertTrue(missingBody.contains("ownership.removeSongOperation("))
    }

    @Test
    fun `missing source uses durable retry instead of multiplying resolver retry loops`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/player/download/runtime/AudioDownloadAttempts.kt"
        ).readText()
        val attemptBody = methodBody(source, "executeDownloadAttempt")
        val retryableIndex = attemptBody.indexOf("throw RetryableDownloadFailureException(")
        val unavailableIndex = attemptBody.indexOf("throw DownloadSourceUnavailableException(")
        val prepareIndex = attemptBody.indexOf("val prepared = try")

        assertTrue(retryableIndex >= 0)
        assertTrue(unavailableIndex < 0)
        assertTrue(prepareIndex > retryableIndex)
        val missingSourceBody = attemptBody.substring(retryableIndex, prepareIndex)
        assertTrue(missingSourceBody.contains("errorCode = \"DOWNLOAD_SOURCE_MISSING\""))
        assertTrue(missingSourceBody.contains("networkUnavailable = !hasConfirmedInternetAccess"))
        assertFalse(missingSourceBody.contains("waitForRetryOrCancellation("))
        assertFalse(missingSourceBody.contains("state.attemptNumber++"))
    }

    private fun methodBody(source: String, methodName: String): String =
        moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.functionBody(
            source = source,
            methodName = methodName
        )
}
