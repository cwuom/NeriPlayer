package moe.ouom.neriplayer.core.player.download

import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.projectFile
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioDownloadManagerPostCoreEnrichmentContractTest {
    @Test
    fun `post core sidecar writes keep the relaxed attempt requirement`() {
        val source = projectFile("modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/player/download/runtime/AudioDownloadCancellation.kt").readText()
        val coverSource = projectFile("modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/player/download/AudioDownloadManager.kt").readText()
        val lyricsSource = projectFile("modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/player/download/sidecar/AudioDownloadSidecars.kt").readText()
        val mutationPermit = methodBody(source, "withNetworkPolicyMutationPermit")
        val coverCommit = coverSource.substringAfter("commitCover = {")
            .substringBefore("rememberPartial = {")
        val lyricWrite = lyricsSource.substringAfter("writeSidecar = {")
            .substringBefore("rememberPartial = {")

        assertTrue(source.contains("requireActiveAttempt: Boolean = true"))
        assertTrue(mutationPermit.contains("requireActiveAttempt = requireActiveAttempt"))
        assertTrue(coverCommit.contains("requireActiveAttempt = active"))
        assertTrue(lyricWrite.contains("requireActiveAttempt = active"))
        assertTrue(coverSource.contains("requireActiveAttempt = active,"))
        val trackedCall = methodBody(source, "executeTrackedCall")
        assertTrue(source.contains("internal inline fun <T> executeTrackedCall("))
        assertTrue(source.contains("requireActiveAttempt: Boolean = true"))
        assertTrue(trackedCall.contains("(cancelled.value && requireActiveAttempt) ||"))
        val cancellationGuard = methodBody(source, "ensureSongDownloadNotCancelled")
        assertTrue(
            cancellationGuard.contains(
                "allDownloadsCancelled = cancelled.value && requireActiveAttempt"
            )
        )
        assertTrue(cancellationGuard.contains("clearFenceAllowsWork"))
    }

    private fun methodBody(source: String, methodName: String): String =
        moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.functionBody(
            source = source,
            methodName = methodName
        )
}
