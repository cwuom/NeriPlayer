package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.sourceFamilyFile
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobalDownloadManagerFullDeleteRecoveryContractTest {
    @Test
    fun `full delete writes intent before hiding catalog and clears after durable catalog`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val beginBody = methodBody(source, "beginDownloadedSongDeleteSession")
        val deleteBody = methodBody(source, "deleteDownloadedSongsOnIo")

        val intentIndex = beginBody.indexOf("PersistentDownloadedSongDeleteIntentStore.begin(")
        val publishIndex = beginBody.indexOf("publishDownloadedSongs(")
        assertTrue(intentIndex >= 0)
        assertTrue(publishIndex > intentIndex)
        assertTrue(deleteBody.contains("persistConfirmedEmptyDownloadedSongsCatalog("))
        assertTrue(
            deleteBody.indexOf("PersistentDownloadedSongDeleteIntentStore.clear(") >
                deleteBody.indexOf("persistConfirmedEmptyDownloadedSongsCatalog(")
        )
        assertTrue(deleteBody.contains("deleteAllAfterCancellationSettled("))
        assertTrue(deleteBody.contains("clearFastIndexForConfirmedEmptyLibrary("))
    }

    @Test
    fun `startup reactivates and replays a pending full delete even after fence release`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val initializeBody = methodBody(source, "initialize")
        val pendingIntentIndex = initializeBody.indexOf(
            "PersistentDownloadedSongDeleteIntentStore.hasPending(appContext)"
        )
        val fenceCheckIndex = initializeBody.indexOf(
            "if (PersistentDownloadClearFenceStore.isActive(appContext))"
        )
        val replayIndex = initializeBody.indexOf(
            "scheduleDeferredFullLibraryDeleteRecovery(appContext)"
        )

        assertTrue(pendingIntentIndex >= 0)
        assertTrue(fenceCheckIndex > pendingIntentIndex)
        assertTrue(replayIndex > fenceCheckIndex)
        assertTrue(
            source.contains(
                "internal fun GlobalDownloadManager.scheduleDeferredFullLibraryDeleteRecovery"
            )
        )
        assertTrue(source.contains("ManagedDownloadStorage.currentSnapshotCacheKey(appContext)"))
    }

    @Test
    fun `full delete does not treat its intent as an already active fence`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val cancellationBody = methodBody(source, "requestAllDownloadTaskCancellation")
        val replayBody = methodBody(source, "replayFullLibraryDeleteWithoutCatalog")
        assertTrue(
            cancellationBody.contains(
                "val hadPersistedClearFence = PersistentDownloadClearFenceStore.hasPersistedFence("
            )
        )
        assertTrue(cancellationBody.contains("if (hadPersistedClearFence && !forceConvergence)"))
        assertTrue(
            source.contains(
                "internal suspend fun GlobalDownloadManager.replayFullLibraryDeleteWithoutCatalog"
            )
        )
        assertTrue(replayBody.contains("buildFullLibraryDeletePlan(appContext"))
        assertTrue(source.contains("isFullLibraryDeleteCancellationSettled(appContext)"))
    }

    @Test
    fun `full delete uses managed snapshot fallback and keeps intent for residual references`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val deleteBody = methodBody(source, "deleteDownloadedSongsOnIo")

        assertTrue(deleteBody.contains("buildFullLibraryDeletePlan(appContext"))
        val remainingIndex = deleteBody.indexOf(
            "val remainingReferences = verifiedRemainingReferences"
        )
        val clearIndex = deleteBody.indexOf(
            "PersistentDownloadedSongDeleteIntentStore.clear(appContext)"
        )
        assertTrue(remainingIndex >= 0)
        assertTrue(clearIndex > remainingIndex)
        assertTrue(deleteBody.contains("remainingReferences.isEmpty()"))
    }

    @Test
    fun `post core enrichment retry is gated by the clear fence`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val enrichmentBody = methodBody(source, "enrichCoreCommittedDownload")
        assertTrue(enrichmentBody.contains("val clearBlocked = isDownloadClearFenceActive"))
        assertTrue(enrichmentBody.contains("val canRetry = !clearBlocked"))
        assertTrue(!enrichmentBody.contains("AudioDownloadManager.cancellation.isAllDownloadsCancelled()"))
        assertTrue(!source.contains("allDownloadsCancelled = AudioDownloadManager.cancellation.isAllDownloadsCancelled()"))
    }

    @Test
    fun `full delete deferred and failed paths schedule durable recovery`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val recoveryBody = methodBody(source, "scheduleFullLibraryDeleteRecoveryIfNeeded")
        val asyncDeleteBody = methodBody(source, "deleteDownloadedSongs")
        val resultDeleteBody = methodBody(source, "deleteDownloadedSongsWithResult")

        assertTrue(recoveryBody.contains("session.fullLibraryDelete"))
        assertTrue(recoveryBody.contains("session.deleteIntentDurable"))
        assertTrue(recoveryBody.contains("scheduleDeferredFullLibraryDeleteRecovery(context)"))
        assertTrue(asyncDeleteBody.contains("scheduleFullLibraryDeleteRecoveryIfNeeded("))
        assertTrue(resultDeleteBody.contains("scheduleFullLibraryDeleteRecoveryIfNeeded("))
        assertTrue(resultDeleteBody.contains("deleteLease.close()"))
    }

    @Test
    fun `full delete cancellation skips duplicate provider cleanup before snapshot delete`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val cancellationBody = methodBody(source, "requestAllDownloadTaskCancellation")
        val entryBody = methodBody(source, "cancelDownloadTasksInBackground")
        val stageBody = methodBody(source, "runDownloadClearSettlement")

        assertTrue(
            cancellationBody.contains(
                "skipProviderArtifactCleanup =\n" +
                    "                                purpose == DownloadClearPurpose.FULL_LIBRARY_DELETE"
            )
        )
        assertTrue(entryBody.contains("skipProviderArtifactCleanup = skipProviderArtifactCleanup"))
        assertTrue(
            stageBody.contains(
                "if (request.awaitProviderCleanup && !request.skipProviderArtifactCleanup)"
            )
        )
        assertTrue(stageBody.contains("if (request.skipProviderArtifactCleanup)"))
        assertTrue(
            stageBody.indexOf("if (request.skipProviderArtifactCleanup)") <
                stageBody.lastIndexOf("if (request.awaitProviderCleanup)")
        )
    }

    @Test
    fun `full delete persists precise references before normal and replay execution`() {
        val plannerSource = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/cleanup/ManagedDownloadDeletePlanner.kt"
        ).readText()
        val managerSource = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        assertTrue(!plannerSource.contains("compactedDirectoryReferences"))
        for (method in listOf("deleteDownloadedSongsOnIo", "replayFullLibraryDeleteWithoutCatalog")) {
            val body = methodBody(managerSource, method)
            val persist = body.indexOf("PersistentDownloadedSongDeleteIntentStore.mergeOwnedReferences(")
            val delete = body.indexOf("ManagedDownloadStorage.deleteFullLibraryReferences(")
            assertTrue("$method must persist before physical deletion", persist >= 0 && persist < delete)
        }
        val normal = methodBody(managerSource, "deleteDownloadedSongsOnIo")
        assertTrue(normal.lastIndexOf("PersistentDownloadedSongDeleteIntentStore.mergeOwnedReferences(") <
            normal.lastIndexOf("ManagedDownloadStorage.deleteFullLibraryReferences("))
    }

    @Test
    fun `durable full delete awaits physical cleanup instead of returning accepted songs`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val deleteBody = methodBody(source, "deleteDownloadedSongsWithResultImpl")
        assertTrue(!deleteBody.contains("physicalCleanupPending = true"))
        assertTrue(!deleteBody.contains("deletedSongs = targetSongs"))
        assertTrue(deleteBody.contains("deleteDownloadedSongsOnIo(appContext, session)"))
        assertTrue(deleteBody.contains(".await()"))
        assertTrue(!source.contains("FULL_LIBRARY_DELETE_ACK_TARGET_MS"))
    }

    private fun methodBody(source: String, methodName: String): String =
        moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.functionBody(
            source = source,
            methodName = methodName
        )
}
