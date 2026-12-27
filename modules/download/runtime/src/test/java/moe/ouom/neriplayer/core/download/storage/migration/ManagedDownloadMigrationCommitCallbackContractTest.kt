package moe.ouom.neriplayer.core.download.storage.migration

import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.functionBody
import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.projectFile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagedDownloadMigrationCommitCallbackContractTest {
    @Test
    fun `normal migration switches directory only after cleanup commit`() {
        val source = readStorageSource()
        val migrationBody = functionBody(source, "commitVerifiedMigration")
        val cleanupIndex = migrationBody.indexOf(
            "val cleanupResult = migrationFinalizer.cleanupMigratedEntriesDetailed("
        )
        val committedJournalIndex = migrationBody.indexOf(
            "phase = ManagedMigrationReplacementJournalPhase.DIRECTORY_COMMITTED",
            cleanupIndex
        )
        val callbackIndex = migrationBody.indexOf("onTargetVerified()", committedJournalIndex)

        assertTrue(cleanupIndex >= 0)
        assertTrue(committedJournalIndex > cleanupIndex)
        assertTrue(callbackIndex > committedJournalIndex)
        assertTrue(
            migrationBody.substring(cleanupIndex, callbackIndex).contains(
                "replacementJournal?.let { checkpoints.onReplacementJournalUpdated(it) }"
            )
        )
    }

    @Test
    fun `directory callback failure keeps committed data and returns transient`() {
        val source = readStorageSource()
        val migrationBody = functionBody(source, "commitVerifiedMigration")
        val callbackIndex = migrationBody.lastIndexOf("onTargetVerified()")
        val finishIndex = migrationBody.indexOf("progressTracker.finishAll()", callbackIndex)
        val callbackBlock = migrationBody.substring(callbackIndex, finishIndex)

        assertTrue(callbackIndex >= 0)
        assertTrue(finishIndex > callbackIndex)
        assertTrue(callbackBlock.contains("NPLogger.w("))
        assertTrue(callbackBlock.contains("ManagedDownloadMigrationException.transient("))
        assertFalse(callbackBlock.contains("invalidateCopyReceipts("))
        assertFalse(callbackBlock.contains("rollbackMigratedEntries("))
    }

    @Test
    fun `committed journal recovery still invokes directory callback`() {
        val source = readStorageSource()
        val migrationBody = functionBody(source, "finishPreviouslyCommitted")
        val committedBranch = migrationBody
            .substringAfter(
                "if (persistedPhase == ManagedMigrationReplacementJournalPhase.DIRECTORY_COMMITTED)"
            )
            .substringBefore("if (shouldRetryActiveMigrationJournal(")

        assertTrue(committedBranch.contains("onTargetVerified()"))
    }

    private fun readStorageSource(): String = projectFile(
        "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/storage/facade/ManagedDownloadStorageMigrationAttempt.kt"
    ).readText()
}
