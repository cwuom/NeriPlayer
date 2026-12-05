package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.functionBody
import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.projectFile
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchDownloadWorkflowExitContractTest {
    @Test
    fun `batch admission failures exit before launch or durable recovery`() {
        val gate = batchBody("BatchDownloadStartup.kt", "launchBatchDownloadStartup")
        assertInOrder(gate, "beforeStartup() ?: return@launch", "batchDownloadStartupMutex.withLock")

        val startup = batchBody("GlobalDownloadManagerBatchPrepare.kt", "prepareBatchDownloadStartup")
        assertInOrder(
            startup,
            "prepareDurableBatchSnapshot(selection, preflight, admittedSongKeys)",
            "if (preflight.trafficRiskConfirmationRequested) { return }",
            "if (!batchCreated || preflight.preparedSnapshot == null)",
            "return }",
            "resumeOwnedBatchDownloadRequests(",
            "admitBatchQueueStaging("
        )
    }

    @Test
    fun `missing host payload exits before host handoff`() {
        val body = batchBody("recovery/DownloadBatchHostScheduling.kt", "schedulePendingBatchDownload")
        assertInOrder(
            body,
            "val executionRequest = buildPreparedBatchExecutionRequest(",
            ") ?: run {",
            "errorCode = \"OPERATION_PAYLOAD_UNAVAILABLE\"",
            "return@scheduleAdmission }",
            "handOffPreparedBatchRequest("
        )
    }

    @Test
    fun `artifact preparation and finalization return each settlement result to the caller`() {
        val claim = batchBody("GlobalDownloadManagerBatchRecovery.kt", "claimAndPrepareBatchArtifact")
        assertInOrder(
            claim,
            "shouldPreserveBatchPreparationForHandedOffOperation(",
            "return PreparedBatchArtifact(",
            "claimBatchArtifactWithLatestRequest(",
            "return settlePreparedBatchArtifactClaim("
        )
        val artifactSource = "prepare/DownloadBatchArtifactPreparation.kt"
        val finalize = batchBody(artifactSource, "tryFinalizePreparedBatchArtifact")
        assertInOrder(
            finalize,
            "finalization.finalizeCompletedDownload(",
            "catch (cancellation: CancellationException)",
            "catch (_: DownloadStorageMutationDeferredException)",
            "catch (error: Exception)",
            "return settleFinalizedBatchArtifact("
        )
        val settle = batchBody(artifactSource, "settleFinalizedBatchArtifact")
        assertInOrder(
            settle,
            "if (!artifactFinalized)",
            "return false }",
            "settleAndRemoveRecoveredTask("
        )
        val failure = settle.requireDirectSourceBlock(Regex("""if\s*\(\s*!artifactFinalized\s*\)"""))
        assertTrue(
            "unconfirmed finalization must return false even with no operation state",
            Regex("""\{\s*NPLogger\.w\([^()]*\)\s*return\s+false\s*}""").matches(failure.directSourceCode())
        )
    }

    @Test
    fun `individual cancellation exits before the task path or a redundant retry`() {
        val source = "GlobalDownloadManagerCancellation.kt"
        val cancel = batchBody(source, "cancelDownloadTaskDurably")
        assertInOrder(
            cancel,
            "if (task == null) { settleCancellationWithoutTask(",
            "return }",
            "removePendingDownloadQueueOperationIds(",
            "cancelDownloadTaskInBackground("
        )
        val converge = batchBody(source, "runCancellationConvergence")
        assertInOrder(
            converge,
            "val converged = settleCancellationConvergenceRound(",
            "if (converged || !cancellationRecovery.isCancellationCleanupStillCurrent(songKey, cancellationGeneration)) return",
            "val retryDelayMs = cancellationConvergenceDelayMs(attemptIndex + 1)"
        )
    }

    @Test
    fun `clear cleanup still runs when an extracted stage exits`() {
        val source = "clear/DownloadTaskClear.kt"
        val request = batchBody(source, "requestAllDownloadTaskCancellation")
        assertInOrder(
            request,
            "PersistentDownloadClearFenceStore.currentEpoch(appContext)",
            "downloadAdmissionGate.beginClear()",
            "taskStore.beginClearPresentation(",
            "return scope.launch { runTaskClear(session) }"
        )
        val clear = batchBody(source, "runTaskClear")
        assertInOrder(
            clear,
            "PersistentDownloadClearFenceStore.activate(",
            "try { executeTaskClear(",
            "finally { finishTaskClearPresentation(session) }"
        )
    }

    private fun batchBody(file: String, method: String): String {
        val path = "modules/download/runtime/src/main/java/moe/ouom/neriplayer/" +
            "core/download/manager/batch/$file"
        return functionBody(projectFile(path).readText(), method)
    }

    private fun assertInOrder(body: String, vararg steps: String) {
        val normalizedBody = body.replace(Regex("""\s+"""), " ")
        var next = 0
        steps.forEach { step ->
            val index = normalizedBody.indexOf(step, next)
            assertTrue("missing or out of order: $step", index >= next)
            next = index + step.length
        }
    }
}
