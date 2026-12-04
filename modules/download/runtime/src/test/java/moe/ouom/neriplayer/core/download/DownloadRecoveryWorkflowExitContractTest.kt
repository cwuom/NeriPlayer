package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.functionBody
import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.projectFile
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadRecoveryWorkflowExitContractTest {
    @Test
    fun `source root recovery stops before scanning when cancellation cleanup failed`() {
        val body = implementationBody("recovery/GlobalDownloadManagerRecovery.kt", "recoverPendingAudioWritesFromRoot")
        val cleanupIndex = body.indexOf("cleanupCancelledSourcePendingAudio(")
        val exit = Regex("""cancelledSourceCleanup\.failedSummary\?\.let\s*\{\s*return it\s*}""").find(body)
        val scanIndex = body.indexOf("ManagedDownloadStorage.scanPendingAudioWrites(")

        assertTrue(cleanupIndex >= 0)
        assertTrue(exit != null && exit.range.first > cleanupIndex && scanIndex > exit.range.last)
    }

    @Test
    fun `pending audio recovery exits its song lock after either dedicated publication path`() {
        val body = implementationBody("recovery/GlobalDownloadManagerRecovery.kt", "recoverPendingAudioWrite")
        val songLockIndex = body.indexOf("withSongExecutionLock(song.stableKey())")
        val finalizationIndex = body.indexOf("finalizeCompletedDownload(")

        assertTrue(songLockIndex >= 0)
        for (helper in listOf("promoteSourcePendingAudioLocked", "publishRecoveredPendingAudioLocked")) {
            val exit = Regex("""itemResolved\s*=\s*$helper\([^)]*\)\s*return@withSongExecutionLock""").find(body)
            assertTrue(exit != null && exit.range.first > songLockIndex && finalizationIndex > exit.range.last)
        }
    }

    @Test
    fun `published audio and cover recovery leave their song lock after the helper`() {
        val recovery = "recovery/GlobalDownloadManagerRecovery.kt"
        val helpers = mapOf(
            "recoverUnfinalizedPublishedAudioFromRoot" to "recoverUnfinalizedPublishedAudioLocked",
            "repairFinalizedDownloadedCoversFromRoot" to "repairFinalizedDownloadedCoverLocked"
        )
        helpers.forEach { (method, helper) ->
            val body = implementationBody(recovery, method)
            assertTrue(
                Regex("""withSongExecutionLock\(song\.stableKey\(\)\)\s*\{\s*$helper\([^)]*\)\s*}""")
                    .containsMatchIn(body)
            )
        }
    }

    @Test
    fun `startup and migration helpers end under their existing locks and leases`() {
        val startupBody = implementationBody("facade/GlobalDownloadManagerFacadeBootstrap.kt", "runStartupRecoveryAttempt")
        val startupLock = startupBody.indexOf("startupRecoveryState.startupRecoveryMutex.withLock recovery@{")
        val startupTail = Regex("""recoverAndScanStartupCatalog\([^)]*\)\s*}\s*}$""").find(startupBody)
        val migrationBody = implementationBody(
            "facade/DownloadMigrationRecovery.kt",
            "reconcilePendingDownloadsBeforeMigrationDetailed"
        )
        val migrationTail = Regex(
            """recoverMigrationPendingAudio\([^)]*\)\s*}\s*finally\s*\{\s*mutationLease\?\.close\(\)\s*}"""
        ).find(migrationBody)

        assertTrue(startupLock >= 0 && startupTail != null && startupTail.range.first > startupLock)
        assertTrue(migrationTail != null)
    }

    @Test
    fun `resumable recovery exits when no recovery plan is admitted`() {
        val body = implementationBody("recovery/DownloadPendingRecovery.kt", "recoverPendingResumableDownloadsLocked")
        val exit = Regex("""prepareResumableRecoveryPlan\([^)]*\)\s*\?:\s*return false\b""").find(body)
        val scheduleIndex = body.indexOf("scheduleResumableRecovery(")

        assertTrue(exit != null && scheduleIndex > exit.range.last)
    }

    @Test
    fun `startup switches no tasks to network wait when recovery candidates cannot be prepared`() {
        val body = implementationBody(
            "runtime/GlobalDownloadManagerNetwork.kt",
            "deferPendingDownloadRecoveryForNetworkPolicyIfNeeded"
        )
        val exit = Regex("""prepareNetworkPolicyRecovery\([^)]*\)\s*\?:\s*return emptySet\(\)""").find(body)
        val publishIndex = body.indexOf("applyStartupRecoveryNetworkPolicy(")

        assertTrue(exit != null && publishIndex > exit.range.last)
    }

    @Test
    fun `interruption publication remains the last action under its mutex`() {
        val body = implementationBody(
            "runtime/GlobalDownloadManagerNetwork.kt",
            "publishMobileDataDownloadInterruptionRequestIfNeeded"
        )
        val lockIndex = body.indexOf("networkPolicy.interruptionRequestMutex.withLock {")
        val epochCheck = body.lastIndexOf("isMobileDataDownloadInterruptionSnapshotCurrent(")
        val publication = Regex("""publishCurrentMobileDataInterruptionLocked\([^)]*\)\s*}\s*}$""").find(body)

        assertTrue(lockIndex >= 0 && epochCheck > lockIndex)
        assertTrue(publication != null && publication.range.first > epochCheck)
    }

    @Test
    fun `rejected cached audio remains unavailable after reconciliation`() {
        val body = implementationBody("runtime/GlobalDownloadManagerPlayback.kt", "findFastCachedDownloadedSong")

        assertTrue(Regex("""reconcileRejectedFastDownloadedSong\([^)]*\)\s*return null\s*}$""").containsMatchIn(body))
    }

    @Test
    fun `unfinalized audio returns the dedicated validation result before reuse`() {
        val body = implementationBody("runtime/GlobalDownloadManagerPlayback.kt", "validateExistingDownloadedAudio")
        val exit = Regex(
            """return validateUnfinalizedDownloadedAudio\([^)]*metadata\s*\?:\s*return null\)"""
        ).find(body)
        val finalizedProbeIndex = body.indexOf("val hasReadableAudio =")

        assertTrue(exit != null && finalizedProbeIndex > exit.range.last)
    }

    private fun implementationBody(file: String, method: String): String {
        val source = projectFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/" + file
        ).readText()
        return functionBody(source, method)
    }
}
