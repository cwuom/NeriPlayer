package moe.ouom.neriplayer.core.download

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.functionBody
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.execution.worker.DownloadPumpCompletion
import moe.ouom.neriplayer.core.download.execution.worker.PostCoreDownloadRecoveryWorker
import moe.ouom.neriplayer.core.download.manager.batch.BATCH_HOST_CLASS
import moe.ouom.neriplayer.core.download.manager.batch.BatchHostShadow
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.manager.batch.queuedBatchSession
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadRuntimeTestSupport
import moe.ouom.neriplayer.core.download.manager.wiring.DownloadRuntimeDependencies
import moe.ouom.neriplayer.core.download.manager.wiring.GlobalDownloadManagerRuntimeWiring
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadExecutionPumpResult
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadExecutionSchedule
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class BatchDownloadExecutionHostCharacterizationTest {
    @get:Rule
    val directory = TemporaryFolder()

    private fun withPreparedBatch(
        block: suspend DownloadClearTestHarness.(GlobalDownloadManagerRuntimeWiring, BatchDownloadSession) -> Unit
    ) = runBlocking {
        val harness = DownloadClearTestHarness(directory)
        harness.setUp()
        val manager = harness.manager
        val songs = listOf(testSong(94_001L), testSong(94_002L))
        try {
            val wiring = DownloadRuntimeTestSupport().wiring
            val session = queuedBatchSession(harness.context, songs)
            assertTrue(wiring.downloadBatchPreparation.prepareBatchDownloadTasks(session, songs))
            session.operationRequestsBySongKey.values.forEach { request ->
                session.enqueue(request.song, session.preparedAttemptIds.getValue(request.song.stableKey()), request.operationId)
            }
            harness.block(wiring, session)
        } finally {
            try {
                harness.tearDown()
            } finally {
                BatchHostShadow.reset()
                manager.invalidateDownloadRequestGenerations(songs.map { it.stableKey() })
                manager.clearBatchDownloadPresentation()
                songs.forEach { song ->
                    manager.taskStore.removeDownloadTask(song.stableKey())
                    manager.progressCheckpoints.latestProgressStore.remove(request(song).operationId)
                }
            }
        }
    }

    @Test
    @Config(shadows = [BatchHostShadow::class], instrumentedPackages = [BATCH_HOST_CLASS])
    fun `cancellation after preparation prevents a queued handoff`() = withPreparedBatch { wiring, session ->
        val (cancelled, live) = session.pendingSongs
        fixture.rewrite(cancelled.operationId) { it.copy(state = "CANCELLED") }

        wiring.downloadBatchHostScheduling.schedulePendingBatchDownloads(session, session.preparedAttemptIds)

        assertEquals(listOf(live.operationId), BatchHostShadow.requests.map { it.operationId })
        assertEquals("CANCELLED", fixture.state(cancelled.operationId))
    }

    @Test
    @Config(shadows = [BatchHostShadow::class], instrumentedPackages = [BATCH_HOST_CLASS])
    fun `a prepared request for another operation cannot be scheduled`() = withPreparedBatch { wiring, session ->
        val (first, other) = session.pendingSongs
        val key = first.song.stableKey()
        session.scheduleMetadataBySongKey[key] =
            session.scheduleMetadataBySongKey.getValue(key).copy(operationId = other.operationId)

        ManagedDownloadDirectoryMutationFence.closeAndDrain().use {
            wiring.downloadBatchHostScheduling.schedulePendingBatchDownload(session, first, session.preparedAttemptIds)
        }

        assertTrue(BatchHostShadow.requests.isEmpty())
        assertEquals("RETRYABLE", fixture.state(first.operationId))
        assertEquals("QUEUED", fixture.state(other.operationId))
    }

    @Test
    @Config(shadows = [BatchHostShadow::class], instrumentedPackages = [BATCH_HOST_CLASS])
    fun `each queued member reaches the host once with its durable identity`() = withPreparedBatch { wiring, session ->
        wiring.downloadBatchHostScheduling.schedulePendingBatchDownloads(session, session.preparedAttemptIds)

        val identity = requireNotNull(session.durableBatchIdentity)
        val queued = session.requestedSongs.map { fixture.member(identity, it).operationId }
        assertEquals(queued, BatchHostShadow.requests.map { it.operationId })
        assertEquals(queued.toSet(), fixture.operationDao.findAll().map { it.operationId }.toSet())
        BatchHostShadow.requests.forEach { sent ->
            val stored = requireNotNull(fixture.read(sent.operationId))
            assertEquals(stored.song.stableKey(), sent.song.stableKey())
            assertEquals(stored.artifactLeaseId, sent.artifactLeaseId)
            assertEquals(identity.batchId, sent.batchId)
        }
    }

    @Test
    @Config(shadows = [BatchHostShadow::class], instrumentedPackages = [BATCH_HOST_CLASS])
    fun `host rejection leaves the original request available for retry`() = withPreparedBatch { wiring, session ->
        val first = session.pendingSongs.first()
        val before = requireNotNull(fixture.read(first.operationId))
        BatchHostShadow.onSchedule = { _, _ -> DownloadExecutionSchedule.Rejected("no host available") }

        // 目录切换期间共享泵不会立即消费重试记录
        ManagedDownloadDirectoryMutationFence.closeAndDrain().use {
            wiring.downloadBatchHostScheduling.schedulePendingBatchDownload(session, first, session.preparedAttemptIds)
        }

        assertEquals(first.operationId, BatchHostShadow.requests.single().operationId)
        assertEquals("RETRYABLE", fixture.state(first.operationId))
        assertEquals("OS_HOST_REJECTED", fixture.row(first.operationId).lastErrorCode)
        assertEquals(before, fixture.read(first.operationId))
    }

    @Test
    @Config(shadows = [BatchHostShadow::class], instrumentedPackages = [BATCH_HOST_CLASS])
    fun `yielding after an admitted item leaves the next request for the shared pump`() = withPreparedBatch { wiring, session ->
        val first = session.pendingSongs.first()
        val scheduling = wiring.downloadBatchHostScheduling
        assertTrue(scheduling.schedulePendingBatchDownload(session, first, session.preparedAttemptIds))
        session.shouldYieldToSharedPump = true

        scheduling.schedulePendingBatchDownloads(session, session.preparedAttemptIds)

        assertEquals(listOf(first.operationId), BatchHostShadow.requests.map { it.operationId })
        assertEquals("QUEUED", fixture.state(session.pendingSongs.last().operationId))
    }

    @Test
    @Config(shadows = [BatchHostShadow::class], instrumentedPackages = [BATCH_HOST_CLASS])
    fun `recovery hands off every inactive transfer and respects user stops`() = withPreparedBatch { wiring, session ->
        val requests = session.operationRequestsBySongKey.values.toList()
        val stopped = request(testSong(94_003L))
        val committed = request(testSong(94_004L))
        val candidates = requests + stopped + committed
        requests.forEach { request -> fixture.rewrite(request.operationId) { it.copy(state = "RUNNING") } }
        DownloadExecutionRoomStore.upsert(context, stopped, "RUNNING")
        DownloadExecutionRoomStore.upsert(context, committed, "CORE_COMMITTED")
        fixture.rewrite(stopped.operationId) { it.copy(stopRequestedByUser = true) }

        val coordinator = PostCoreDownloadRecoveryWorker.scheduleCoordinator
        val generation = requireNotNull(coordinator.reserveImmediate())
        try {
            wiring.downloadBatchHostScheduling.recoverInFlightDownloadOperations(context, candidates, session.admissionTicket)
            withTimeout(10_000L) { manager.batchPresentations.activeJobsSnapshot().joinAll() }
            assertEquals(
                DownloadPumpCompletion.COMPLETED_WITH_SUCCESSOR,
                coordinator.completeImmediate(generation, DownloadExecutionPumpResult.Completed)
            )
        } finally {
            coordinator.invalidate()
        }

        assertEquals(requests.map(DownloadExecutionRequest::operationId), BatchHostShadow.requests.map { it.operationId })
        assertTrue(fixture.row(stopped.operationId).stopRequestedByUser)
        assertEquals("CORE_COMMITTED", fixture.state(committed.operationId))
    }

    @Test
    fun `batch reuses the durable queue operation instead of creating a second identity`() {
        val source = batchDownloadManagerSource()
        val preparationBody = methodBody(source, "prepareBatchDownloadTasks")
        val schedulingBody = methodBody(source, "schedulePendingBatchDownload")

        assertTrue(
            "batch path must resolve its host request from the persisted queue operation",
            preparationBody.contains("session.operationIdsBySongKey") &&
                schedulingBody.contains("val operationId = request.operationId") &&
                schedulingBody.contains("session.operationRequestsBySongKey")
        )
        assertFalse(
            "batch path must not create a second operation after queue persistence",
            preparationBody.contains("ensureQueuedOperationForSong") ||
                schedulingBody.contains("ensureQueuedOperationForSong") ||
                schedulingBody.contains("val operationId = UUID.randomUUID().toString()")
        )
    }

    @Test
    fun `batch artifact lease is owned by the durable queue operation`() {
        val source = batchDownloadManagerSource()
        val artifactBody = methodBody(source, "claimAndPrepareBatchArtifact")

        assertTrue(
            "batch claim must use the durable artifact lease identity",
            artifactBody.contains(
                "val operationId = session.operationIdsBySongKey[songKey]"
            ) &&
                artifactBody.contains(
                    "leaseOwnerId = operationRequest.artifactLeaseId"
                ) &&
                artifactBody.contains("operationId = operationId")
        )
    }

    @Test
    fun `batch does not cache in flight artifact ownership across preparation retries`() {
        val source = batchDownloadManagerSource()
        val artifactBody = methodBody(source, "claimAndPrepareBatchArtifact")

        assertTrue(
            "an in-flight lease must be rechecked instead of surviving for the whole batch",
            artifactBody.contains("takeUnless { claim -> claim is ManagedDownloadArtifactClaim.InFlight }") &&
                artifactBody.contains("session.artifactClaims.remove(songKey)")
        )
        assertTrue(
            "a lease with no durable or in-memory owner must be reclaimed explicitly",
            artifactBody.contains("reclaimOrphanedTransferLeaseIfSafe(")
        )
    }

    @Test
    fun `orphan reclaim does not let the current retry operation self lock`() {
        val source = batchDownloadManagerSource()
        val reclaimBody = downloadManagerWorkflowBody(source, "reclaimOrphanedTransferLeaseIfSafe")

        assertTrue(reclaimBody.contains("candidateId == normalizedOperationId"))
        assertTrue(reclaimBody.contains("readOperationHeaders("))
        assertTrue(reclaimBody.contains("explicitlyCancelledOperationIds"))
    }

    @Test
    fun `terminal callbacks settle batches by operation identity when task state is gone`() {
        val source = batchDownloadManagerSource()
        val taskStatusBody = methodBody(source, "updateTaskStatus")
        val terminalBody = methodBody(source, "persistBatchMemberTerminal")
        val presentationBody = methodBody(source, "markBatchDownloadPresentationTerminal")

        assertTrue(source.contains("operationId: String? = null"))
        assertTrue(taskStatusBody.contains("!updated && operationId.isNullOrBlank()"))
        assertTrue(terminalBody.contains("markBatchMembersForOperation("))
        assertTrue(presentationBody.contains("val effectiveOperationId"))
    }

    @Test
    fun `batch launch delegates preparation and scheduling out of its coroutine lambda`() {
        val source = batchDownloadManagerSource()
        val launchBody = methodBody(source, "startBatchDownloadConfirmed")

        assertTrue(
            "the launch lambda must delegate instead of inlining a large batch state machine",
            launchBody.contains("runBatchDownloadSession(")
        )
        assertFalse(
            "the launch body must not own artifact claims directly",
            launchBody.contains("managedDownloadArtifactCoordinator.claim(")
        )
        assertFalse(
            "the launch body must not own individual OS scheduling directly",
            launchBody.contains("DownloadExecutionHosts.default.schedule(")
        )
    }

    @Test
    fun `schedule rejection keeps the durable operation journal`() {
        val source = batchDownloadManagerSource()
        val schedulingBody = methodBody(source, "schedulePendingBatchDownload")
        val rejectionBlocks = Regex(
            "DownloadExecutionSchedule\\.Rejected[\\s\\S]{0,700}"
        ).findAll(schedulingBody).map { it.value }.toList()

        assertTrue("expected OS host rejection handling", rejectionBlocks.isNotEmpty())
        assertTrue(
            "rejected scheduling must leave the operation journal for retry",
            rejectionBlocks.all { block -> !block.contains("DownloadExecutionRoomStore.delete") }
        )
    }

    @Test
    fun `queued host stages publish through the durable task projection`() {
        val source = batchDownloadManagerSource()
        val stageBody = methodBody(source, "publishDownloadStage")

        assertTrue(stageBody.contains("updateDownloadProgress("))
        assertTrue(stageBody.contains("DownloadProgress("))
        assertFalse(stageBody.contains("AudioDownloadManager.progressPublisher.publishStageProgress("))
    }

    @Test
    fun `batch scheduling stops after the first admission expires`() = runBlocking {
        val manager = GlobalDownloadManager
        val audio = buildAudioDownloadCollaborators()
        val catalogEntry = DownloadOptimisticCatalogEntry(manager.downloadedSongCatalog)
        val wiring = GlobalDownloadManagerRuntimeWiring(audio, DownloadRuntimeDependencies(audio, catalogEntry))
        val songs = listOf(testSong(101L), testSong(102L))
        val gate = manager.downloadAdmissionGate
        val session = BatchDownloadSession(
            context = ApplicationProvider.getApplicationContext(),
            requestedSongs = songs,
            sourceSongCount = songs.size,
            cleanupBeforeStart = false,
            requestGeneration = 0L,
            admissionTicket = gate.ticket(),
            deferForNetworkPolicy = false,
            userInitiated = true,
            operationIdsBySongKey = emptyMap(),
            operationRequestsBySongKey = emptyMap(),
            batchPresentationId = 1L
        )
        songs.forEach { song -> session.enqueue(song, attemptId = song.id, operationId = "op-${song.id}") }
        gate.runClear(gate.beginClear()) {}

        wiring.downloadBatchHostScheduling.schedulePendingBatchDownloads(session, pendingAttemptIds = emptyMap())

        assertEquals(setOf(songs.first().stableKey()), session.scheduledSongKeys)
    }

    @Test
    fun `batch scheduling yields to the shared pump when requested`() {
        val source = batchDownloadManagerSource()
        val batchBody = methodBody(source, "schedulePendingBatchDownloads")
        val callIndex = batchBody.indexOf("val admitted = schedulePendingBatchDownload(")
        val signatureIndex = source.indexOf(
            "internal suspend fun schedulePendingBatchDownload("
        )
        val returnTypeIndex = source.indexOf("): Boolean {", signatureIndex)
        val afterCall = batchBody.substring(callIndex.coerceAtLeast(0))

        assertTrue(callIndex >= 0)
        assertTrue(
            Regex("""if\s*\(\s*session\.shouldYieldToSharedPump\s*\)\s*\{\s*break\s*}""")
                .containsMatchIn(afterCall)
        )
        assertTrue(signatureIndex >= 0)
        assertTrue(returnTypeIndex > signatureIndex)
    }

    @Test
    fun `batch clears stale cancellation identities before reading in flight operations`() {
        val source = batchDownloadManagerSource()
        val batchBody = methodBody(source, "startBatchDownload")
        val admittedIndex = batchBody.indexOf("val admittedSongs =")
        val clearIndex = batchBody.indexOf(
            "clearSongCancellationForFreshStart(",
            admittedIndex
        )
        val inFlightIndex = batchBody.indexOf("val inFlightOperationsBySongKey =", admittedIndex)

        assertTrue(admittedIndex >= 0)
        assertTrue("fresh-start fence must precede in-flight reuse", clearIndex > admittedIndex)
        assertTrue("in-flight lookup must follow the fresh-start fence", inFlightIndex > clearIndex)
    }

    @Test
    fun `batch staging stops when preflight rejects a stage`() {
        val source = batchDownloadManagerSource()
        val stagingBody = functionBody(source, "stageAdmittedBatchSongs")

        listOf(
            "findAdmittedBatchCandidates",
            "findBatchStageCandidatesAfterCancellation",
            "settlePreviouslyCompletedBatchSongs"
        ).forEach { step ->
            assertTrue(
                "$step must terminate staging on a null result",
                Regex("""\b$step\([^)]*\)\s*\?: return\b""").containsMatchIn(stagingBody)
            )
        }
    }

    @Test
    fun `batch preparation exits before continuing after a handled artifact or rejected window`() {
        val source = batchDownloadManagerSource()
        val preparationBody = functionBody(source, "prepareAndScheduleBatchDownloadSession")
        val songBody = functionBody(source, "prepareBatchDownloadSongAdmitted")

        assertTrue(
            Regex(
                """if\s*\(!prepareBatchSessionArtifactClaims\([^)]*\)\)\s*\{\s*""" +
                    """batchPresentation\.clearBatchDownloadPresentationWithoutOutstandingWork\(session\)\s*return\b"""
            ).containsMatchIn(preparationBody)
        )
        assertTrue(exitsWhenBatchStepReturns(preparationBody, "!prepareClaimableBatchWindow"))
        assertTrue(exitsWhenBatchStepReturns(songBody, "settleClaimedBatchArtifactIfPossible"))
        assertTrue(exitsWhenBatchStepReturns(songBody, "settlePreparedBatchAudioIfPresent"))
    }

    @Test
    fun `batch host admission exits before request creation when scheduling is disallowed`() {
        val schedulingBody = functionBody(batchDownloadManagerSource(), "schedulePendingBatchDownload")
        val exitedAdmission = Regex(
            """if\s*\(!canSchedulePreparedBatchRequest\([^)]*\)\s*\)\s*\{\s*return@scheduleAdmission\b"""
        ).find(schedulingBody)

        assertTrue("rejected scheduling must exit the admission callback", exitedAdmission != null)
        assertTrue(
            schedulingBody.indexOf("buildPreparedBatchExecutionRequest(") >
                checkNotNull(exitedAdmission).range.last
        )
    }

    private fun exitsWhenBatchStepReturns(body: String, step: String): Boolean =
        Regex("""if\s*\(${Regex.escape(step)}\([^)]*\)\s*\)\s*\{\s*return\b""").containsMatchIn(body)

    private fun methodBody(source: String, methodName: String): String =
        downloadManagerWorkflowBody(source, methodName)
}
