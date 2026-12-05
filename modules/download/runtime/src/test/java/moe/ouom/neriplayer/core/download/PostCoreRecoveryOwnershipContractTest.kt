package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.functionBody
import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.sourceFamilyFile
import org.junit.Assert.assertTrue
import org.junit.Test

class PostCoreRecoveryOwnershipContractTest {
    @Test
    fun `post core recovery rechecks active enrichment after taking the song lock`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/runtime/" +
                "DownloadPostCoreOperationRecovery.kt"
        ).readText()
        val body = downloadManagerWorkflowBody(source, "recoverPostCoreDownloadOperation")
        val lockIndex = body.indexOf("withSongExecutionLock(song.stableKey())")
        val activeOwnerIndex = body.indexOf("assetEnrichmentCoordinator.isActive(operationId)")
        val artifactClaimIndex = body.indexOf("claimArtifactForRecovery(")

        assertTrue(source.contains("internal suspend fun recoverPostCoreDownloadOperation("))
        assertTrue(lockIndex >= 0)
        assertTrue(activeOwnerIndex > lockIndex)
        assertTrue(artifactClaimIndex > activeOwnerIndex)
        val caller = functionBody(source, "recoverPostCoreDownloadOperation")
        assertTrue(
            Regex("""restorePostCoreRecoveryAttempt\([^)]*\)\s*\?:\s*return@withSongExecutionLock""")
                .containsMatchIn(caller)
        )
    }

    @Test
    fun `post core worker uses the shared durable recovery lease claim`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/runtime/" +
                "DownloadPostCoreOperationRecovery.kt"
        ).readText()
        val body = downloadManagerWorkflowBody(source, "recoverPostCoreDownloadOperation")

        assertTrue(body.contains("claimArtifactForRecovery("))
        assertTrue(!body.contains("managedDownloadArtifactCoordinator.claim("))
    }

    @Test
    fun `manual retry reaches the bounded post core overflow slot`() {
        val requestSource = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/runtime/" +
                "GlobalDownloadManagerRequest.kt"
        ).readText()
        val finalizationSource = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/commit/" +
                "GlobalDownloadManagerFinalization.kt"
        ).readText()
        val coreCommitSource = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/commit/" +
                "GlobalDownloadManagerCoreCommit.kt"
        ).readText()
        val resumeSource = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/facade/" +
                "GlobalDownloadManagerFacadeRuntime.kt"
        ).readText()

        assertTrue(resumeSource.contains("manualRetry = true"))
        assertTrue(requestSource.contains("expeditedAssetEnrichment = true"))
        assertTrue(finalizationSource.contains("expeditedAssetEnrichment = expeditedAssetEnrichment"))
        assertTrue(coreCommitSource.contains("allowSingleOverflow = expeditedAssetEnrichment"))
    }
}
