package moe.ouom.neriplayer.core.download.execution

import moe.ouom.neriplayer.core.download.downloadManagerWorkflowBody
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadExecutionCoreCommitRecoveryContractTest {
    @Test
    fun `recovery promotes only waiting or retryable operations`() {
        val source = readSource(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/execution/persistence/" +
                "recovery/DownloadExecutionRoomRecoveryStore.kt"
        )
        val body = methodBody(source, "reconcileCoreCommitJournal")
        val transition = methodBody(source, "reconcileCoreCommitState")

        assertTrue(transition.contains("CORE_COMMIT_RECOVERY_SOURCE_STATES"))
        val states = readSource(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/execution/persistence/" +
                "DownloadExecutionRoomStates.kt"
        ).substringAfter("val CORE_COMMIT_RECOVERY_SOURCE_STATES").substringBefore("internal val")
        assertTrue(states.contains("WAITING_STORAGE_MUTATION_OPERATION_STATE"))
        assertTrue(states.contains("\"RETRYABLE\""))
        assertTrue(body.contains("reconcileCoreCommitState(dao, current, normalizedOperationId, coreMetadataDurable)"))
        assertTrue(transition.contains("state = \"COMMITTING\""))
        assertTrue(body.contains("stopRequestedByUser"))
        assertFalse((body + transition).contains("dao.upsert("))
        assertFalse((body + transition).contains("dao.insert("))
    }

    @Test
    fun `core recovery validates callback identity and preserves blocked state details`() {
        val source = readSource(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        )
        val body = downloadManagerWorkflowBody(source, "completeCoreDownloadAndEnqueueEnrichment")

        assertTrue(body.contains("stableKey = songKey"))
        assertTrue(body.contains("expectedAttemptId = expectedAttemptId"))
        assertTrue(body.contains("coreMetadataDurable = coreMetadataReady || coreMetadataWritten"))
        assertTrue(body.contains("state=\${recovery.state}"))
        assertTrue(body.contains("stopRequested=\${recovery.stopRequestedByUser}"))
        assertFalse(body.contains("DownloadExecutionRoomStore.upsert("))
    }

    private fun readSource(relativePath: String): String {
        var directory = File(System.getProperty("user.dir") ?: ".")
        repeat(6) {
            val candidate = File(directory, relativePath)
            if (candidate.isFile) return moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.resolve(candidate).readText()
            directory = directory.parentFile ?: return@repeat
        }
        error("project source file not found: $relativePath")
    }

    private fun methodBody(source: String, methodName: String): String =
        moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.functionBody(
            source = source,
            methodName = methodName
        )
}
