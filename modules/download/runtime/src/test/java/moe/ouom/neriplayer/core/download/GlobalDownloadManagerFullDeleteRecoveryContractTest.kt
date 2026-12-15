package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.projectFile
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
        val deleteBody = downloadManagerWorkflowBody(source, "deleteDownloadedSongsOnIo")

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
        val initializeBody = downloadManagerWorkflowBody(source, "initialize")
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
        val attemptBody = methodBody(source, "runStartupRecoveryAttempt")
        val resumeGuard = Regex(
            """if\s*\(resumePersistedClearAtStartup\([^)]*\)\)\s*\{\s*return@recovery\s*\}"""
        ).find(attemptBody)
        assertTrue(resumeGuard != null)
        assertTrue(
            requireNotNull(resumeGuard).range.last <
                attemptBody.indexOf("restoreStartupDownloadExecution(")
        )
        assertTrue(
            source.contains(
                "internal fun scheduleDeferredFullLibraryDeleteRecovery"
            )
        )
        assertTrue(source.contains("ManagedDownloadStorage.currentSnapshotCacheKey(appContext)"))
    }

    @Test
    fun `full delete does not treat its intent as an already active fence`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val cancellationBody = downloadManagerWorkflowBody(source, "requestAllDownloadTaskCancellation")
        val replayBody = methodBody(source, "replayFullLibraryDeleteWithoutCatalog")
        assertTrue(
            cancellationBody.contains(
                "val hadPersistedClearFence = PersistentDownloadClearFenceStore.hasPersistedFence("
            )
        )
        assertTrue(cancellationBody.contains("if (hadPersistedClearFence && !forceConvergence)"))
        assertTrue(
            source.contains(
                "internal suspend fun replayFullLibraryDeleteWithoutCatalog"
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
        val deleteBody = downloadManagerWorkflowBody(source, "deleteDownloadedSongsOnIo")

        assertTrue(deleteBody.contains("buildFullLibraryDeletePlan(appContext"))
        val remainingIndex = deleteBody.indexOf(
            "val remainingReferences = deletion.verifiedRemainingReferences"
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
        val enrichmentBody = downloadManagerWorkflowBody(source, "enrichCoreCommittedDownload")
        assertTrue(enrichmentBody.contains("val clearBlocked = isDownloadClearFenceActive"))
        assertTrue(enrichmentBody.contains("val canRetry = !clearBlocked"))
        assertTrue(!enrichmentBody.contains("isAllDownloadsCancelled()"))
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
        val cancellationBody = downloadManagerWorkflowBody(source, "requestAllDownloadTaskCancellation")
        val entryBody = methodBody(source, "cancelDownloadTasksInBackground")
        val stageBody = methodBody(source, "runDownloadClearSettlement")

        assertTrue(
            Regex(
                """skipProviderArtifactCleanup\s*=\s*purpose\s*==\s*DownloadClearPurpose\.FULL_LIBRARY_DELETE"""
            ).containsMatchIn(cancellationBody)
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
    fun `task clear stops before later stages when a helper defers it`() {
        val batchSourceRoot = "modules/download/runtime/src/main/java/moe/ouom/neriplayer/" +
            "core/download/manager/batch/clear/"
        val clearSource = projectFile(batchSourceRoot + "DownloadTaskClear.kt").readText()
        val clearBody = methodBody(clearSource, "executeTaskClear")
        val endIndex = clearBody.indexOf("finalizeTaskClear(")
        val guards = listOf(
            """if\s*\(!ensureTaskClearFence\([^)]*\)\)\s*return\b""",
            """beginTaskClearBatches\([^)]*\)\s*\?:\s*return\b""",
            """captureTaskClearOwnership\([^)]*\)\s*\?:\s*return\b""",
            """if\s*\(tryFastTaskClear\([^)]*\)\)\s*return\b""",
            """if\s*\((?:\w+\.)?convergeDurableTaskClear\([^)]*\)\s*\)\s*\{[^}]*\breturn\s*\}"""
        )
        var previousEnd = 0
        guards.forEach { guard ->
            val branch = Regex(guard).find(clearBody, previousEnd)
            assertTrue("missing task clear exit for $guard", branch != null)
            previousEnd = requireNotNull(branch).range.last + 1
        }
        assertTrue(endIndex > previousEnd)

        val convergenceSource = projectFile(batchSourceRoot + "DownloadTaskClearConvergence.kt").readText()
        val convergenceBody = methodBody(convergenceSource, "convergeTaskClearLoop")
        val unsettledGuard = Regex(
            """if\s*\(!settlement\.isSettled\)\s*\{\s*if\s*\(handleUnsettledTaskClear\([^)]*\)\)\s*continue\s+return\s*\}"""
        ).find(convergenceBody)
        assertTrue(unsettledGuard != null)
        assertTrue(
            requireNotNull(unsettledGuard).range.last <
                convergenceBody.indexOf("purgeSettledTaskClear(")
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
            val body = downloadManagerWorkflowBody(managerSource, method)
            val persist = body.indexOf("PersistentDownloadedSongDeleteIntentStore.mergeOwnedReferences(")
            val delete = body.indexOf("ManagedDownloadStorage.deleteFullLibraryReferences(")
            assertTrue("$method must persist before physical deletion", persist >= 0 && persist < delete)
        }
        val normal = downloadManagerWorkflowBody(managerSource, "deleteDownloadedSongsOnIo")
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
