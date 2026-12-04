package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.sourceFamilyFile
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotIndex
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata

/**
 * 固定启动交接行为，避免缓慢的 SAF 恢复阻塞首次目录发布
 */
class GlobalDownloadManagerStartupArtifactRecoveryContractTest {
    @Test
    fun `startup artifact recovery is dispatched only after a published scan`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val initializeBody = downloadManagerWorkflowBody(source, "initialize")
        val scanIndex = initializeBody.indexOf("catalogScan.scanLocalFilesAwaitImpl(")
        val publishedBranchIndex = initializeBody.indexOf(
            "if (refreshOutcome is ManagedLibraryRefreshOutcome.Published)"
        )
        val handoffIndex = initializeBody.indexOf(
            "admission.scheduleStartupArtifactRecovery(appContext)",
            startIndex = publishedBranchIndex
        )
        val preScanBody = initializeBody.substringBefore("catalogScan.scanLocalFilesAwaitImpl(")

        assertTrue(scanIndex >= 0)
        assertTrue(publishedBranchIndex > scanIndex)
        assertTrue(handoffIndex > publishedBranchIndex)
        assertFalse(preScanBody.contains("recoverPendingAudioWritesFromRoot(appContext)"))
        assertFalse(
            preScanBody.contains("recoverUnfinalizedPublishedAudioFromRoot(appContext)")
        )
        assertTrue(
            preScanBody.contains(
                "ManagedDownloadMigrationWorker.resumePersistedRequestIfNeeded(appContext)"
            )
        )
        assertTrue(
            initializeBody.contains("跳过并行目录扫描")
        )
    }

    @Test
    fun `migration recovery is gated before startup root operations and legacy scheduling`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val initializeBody = downloadManagerWorkflowBody(source, "initialize")
        val migrationProbe = initializeBody.indexOf(
            "ManagedDownloadMigrationWorker.hasPersistedMigrationRecovery(appContext)"
        )
        val migrationResume = initializeBody.indexOf(
            "ManagedDownloadMigrationWorker.resumePersistedRequestIfNeeded(appContext)"
        )
        val legacySchedule = initializeBody.indexOf(
            "LegacyJsonCleanupRequests.schedule("
        )
        val pendingRecovery = initializeBody.indexOf("recoverPendingDownloadsForStartup(")
        val coverRepair = initializeBody.indexOf("repairFinalizedDownloadedCoversFromRoot(")
        val initialScan = initializeBody.indexOf("catalogScan.scanLocalFilesAwaitImpl(")

        assertTrue(migrationProbe >= 0)
        assertTrue(migrationResume > migrationProbe)
        assertTrue(legacySchedule > migrationResume)
        assertTrue(pendingRecovery < legacySchedule)
        assertTrue(coverRepair > pendingRecovery)
        assertTrue(initialScan > coverRepair)
        assertFalse(initializeBody.contains("runDownloadUpgradeOnce(appContext)"))

        val recoveryFailure = initializeBody.indexOf("迁移恢复凭据检查失败")
        assertTrue(recoveryFailure >= 0)
        assertTrue(
            initializeBody.indexOf("return@recovery", recoveryFailure) > recoveryFailure
        )
        assertTrue(
            initializeBody.contains("迁移恢复检查暂时失败，保留请求并跳过启动目录操作")
        )
    }

    @Test
    fun `storage startup defers root cleanup and snapshot warmup while migration is pending`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/ManagedDownloadStorage.kt"
        ).readText()
        val initializeBody = methodBody(source, "initialize")
        val migrationProbe = initializeBody.indexOf("hasPendingStartupMigrationRecovery(appContext)")
        val rootCreation = initializeBody.indexOf("createDefaultRoot(appContext)")
        val stagingCleanup = initializeBody.indexOf("cleanupStagingFiles(appContext)")
        val snapshotWarmup = initializeBody.indexOf("scheduleSnapshotWarmup(appContext)")

        assertTrue(migrationProbe >= 0)
        assertTrue(rootCreation > migrationProbe)
        assertTrue(stagingCleanup > migrationProbe)
        assertTrue(snapshotWarmup > migrationProbe)
        assertTrue(initializeBody.contains("if (!migrationRecoveryPending)"))

        val helperBody = methodBody(source, "hasPendingStartupMigrationRecovery")
        assertTrue(helperBody.contains("readRequest()"))
        assertTrue(helperBody.contains("readReplacementJournal()"))
        assertTrue(helperBody.contains("getWorkInfosForUniqueWork"))
        assertTrue(helperBody.contains("迁移恢复凭据检查失败，延后启动存储清理"))
    }

    @Test
    fun `startup artifact recovery is single flight and failure contained`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val schedulerBody = methodBody(source, "scheduleStartupArtifactRecovery")

        assertTrue(schedulerBody.contains("startupRecoveryState.startupArtifactRecovery.tryBegin()"))
        assertTrue(schedulerBody.contains("scope.launch"))
        assertTrue(schedulerBody.contains("startupRecoveryState.startupRecoveryMutex.withLock"))
        assertTrue(schedulerBody.contains("isDownloadAdmissionTicketCurrent(appContext, admissionTicket)"))
        assertTrue(schedulerBody.contains("catch (error: CancellationException)"))
        assertTrue(schedulerBody.contains("catch (error: Throwable)"))
        assertTrue(schedulerBody.contains("startupRecoveryState.startupArtifactRecovery.finish()"))
    }

    @Test
    fun `startup and cover recovery hold the directory lease across root writes`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val schedulerBody = methodBody(source, "scheduleStartupArtifactRecovery")
        val schedulerLeaseIndex = schedulerBody.indexOf("acquireRecoveryLeaseOrNull(")
        val pendingIndex = schedulerBody.indexOf("port.recoverPendingAudioWritesFromRoot(")
        val publishedIndex = schedulerBody.indexOf(
            "port.recoverUnfinalizedPublishedAudioFromRoot(",
            startIndex = pendingIndex
        )
        val schedulerCloseIndex = schedulerBody.lastIndexOf("directoryMutationLease.close()")

        assertTrue(schedulerLeaseIndex >= 0)
        assertTrue(pendingIndex > schedulerLeaseIndex)
        assertTrue(publishedIndex > pendingIndex)
        assertTrue(schedulerCloseIndex > publishedIndex)

        val coverBody = downloadManagerWorkflowBody(source, "repairFinalizedDownloadedCoversFromRoot")
        val coverLeaseIndex = coverBody.indexOf("acquireRecoveryLeaseOrNull(")
        val snapshotIndex = coverBody.indexOf("buildDownloadLibrarySnapshot(")
        val readIndex = coverBody.indexOf("downloadedAudioMetadataStore.read(")
        val writeIndex = coverBody.indexOf("publishOptimisticDownloadedSongs(")
        val coverCloseIndex = coverBody.lastIndexOf("directoryMutationLease?.close()")

        assertTrue(coverLeaseIndex >= 0)
        assertTrue(snapshotIndex > coverLeaseIndex)
        assertTrue(readIndex > coverLeaseIndex)
        assertTrue(writeIndex > readIndex)
        assertTrue(coverCloseIndex > writeIndex)
        assertTrue(coverBody.contains("目录迁移占用封面恢复入口"))
    }

    @Test
    fun `recovery loops yield and preserve cancellation at bounded batches`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val pendingBody = downloadManagerWorkflowBody(source, "recoverPendingAudioWritesFromRoot")
        val publishedBody = downloadManagerWorkflowBody(source, "recoverUnfinalizedPublishedAudioFromRoot")

        listOf(pendingBody, publishedBody).forEach { body ->
            assertTrue(body.contains("withIndex()"))
            assertTrue(body.contains("STARTUP_ARTIFACT_RECOVERY_YIELD_BATCH_SIZE"))
            assertTrue(body.contains("yield()"))
            assertTrue(body.contains("if (error is CancellationException)"))
        }
        assertTrue(pendingBody.contains("读取 pending 音频失败"))
        assertTrue(publishedBody.contains("读取待收尾下载音频失败"))
    }

    @Test
    fun `restart wakes shared post core recovery without loading all payloads`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val resumeBody = methodBody(source, "resumePostCoreDownloadsAfterProgressRestore")
        val coreBody = downloadManagerWorkflowBody(source, "completeCoreDownloadAndEnqueueEnrichment")
        val repairBody = downloadManagerWorkflowBody(source, "repairPersistedPostCoreBatchCompletions")
        val inFlightRecoveryBody = downloadManagerWorkflowBody(source, "recoverInFlightDownloadOperations")
        val workerSource = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/execution/worker/" +
                "PostCoreDownloadRecoveryWorker.kt"
        ).readText()
        val cancelLegacyBody = methodBody(workerSource, "cancelLegacyPerOperationWork")

        assertTrue(resumeBody.contains("PostCoreDownloadRecoveryWorker.wake(appContext)"))
        assertFalse(resumeBody.contains("listByStatesAnyLibrary("))
        assertFalse(resumeBody.contains("schedulePostCoreEnrichmentRetry("))
        assertTrue(repairBody.contains("cancelLegacyPerOperationWork("))
        assertTrue(cancelLegacyBody.contains("ForegroundDownloadWorker.cancelAll("))
        assertTrue(cancelLegacyBody.contains("WifiBoundDownloadWakeWorker.cancelAll("))
        assertTrue(cancelLegacyBody.contains("UidtDownloadJobService.cancelAll("))
        assertTrue(inFlightRecoveryBody.contains("PostCoreDownloadRecoveryWorker.schedule("))
        assertFalse(inFlightRecoveryBody.contains("recoverPostCoreDownloadOperation("))
        assertTrue(coreBody.contains("assetEnrichmentCoordinator.tryEnqueue("))
        assertTrue(coreBody.contains("if (enrichmentJob == null)"))
        assertTrue(coreBody.contains("DownloadStage.WAITING_HOST"))
    }

    @Test
    fun `restart rearms retryable transfers before restoring task cards and waking the pump`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val initializeBody = downloadManagerWorkflowBody(source, "initialize")
        val batchRestoreIndex = initializeBody.indexOf(
            "restorePersistedBatchDownloadPresentations(appContext)"
        )
        val networkFenceReleaseIndex = initializeBody.indexOf(
            "clearAllOpenBatchNetworkPolicyFences("
        )
        val retryRearmIndex = initializeBody.indexOf(
            "rearmRetryableOperationsAfterProcessRestart("
        )
        val progressRestoreIndex = initializeBody.indexOf("restorePersistedDownloadProgress(")
        val pumpWakeIndex = initializeBody.indexOf(
            "wakeStartupDownloadExecutionAfterProgressRestore("
        )

        assertTrue(batchRestoreIndex >= 0)
        assertTrue(networkFenceReleaseIndex > batchRestoreIndex)
        assertTrue(retryRearmIndex > networkFenceReleaseIndex)
        assertTrue(progressRestoreIndex > retryRearmIndex)
        assertTrue(pumpWakeIndex > progressRestoreIndex)
    }

    @Test
    fun `confirmed network recovery clears retry deadlines before waking the pump`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val wifiBody = downloadManagerWorkflowBody(source, "onWifiBoundDownloadNetworkRestored")
        val recoveryBody = downloadManagerWorkflowBody(source, "recoverPendingDownloadsForNetworkRestored")

        val clearIndex = wifiBody.indexOf("clearAllOpenBatchNetworkPolicyFences(")
        val rearmIndex = wifiBody.indexOf(
            "clearRetryDeadlinesForImmediateRecovery("
        )
        val wakeIndex = wifiBody.indexOf("wakeDownloadExecutionPump(")

        assertTrue(clearIndex >= 0)
        assertTrue(rearmIndex > clearIndex)
        assertTrue(wakeIndex > rearmIndex)
        assertTrue(recoveryBody.contains("restoredNetworkType != TrafficNetworkType.WIFI"))
        assertTrue(recoveryBody.contains("clearRetryDeadlinesForImmediateRecovery("))
        assertTrue(recoveryBody.contains("reason = \"confirmed_network_recovered_"))
    }

    @Test
    fun `artifact recovery keeps the captured admission ticket through core commit`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val pendingBody = downloadManagerWorkflowBody(source, "recoverPendingAudioWritesFromRoot")
        val publishedBody = downloadManagerWorkflowBody(source, "recoverUnfinalizedPublishedAudioFromRoot")
        val coreBody = downloadManagerWorkflowBody(source, "completeCoreDownloadAndEnqueueEnrichment")
        val coreDeclarationStart = source.indexOf(
            "internal suspend fun completeCoreDownloadAndEnqueueEnrichment("
        )
        val coreDeclarationEnd = source.indexOf('{', startIndex = coreDeclarationStart)
        assertTrue(coreDeclarationStart >= 0)
        assertTrue(coreDeclarationEnd > coreDeclarationStart)
        val coreSignature = source.substring(
            coreDeclarationStart,
            coreDeclarationEnd
        )

        assertTrue(pendingBody.contains("admissionTicket = admissionTicket"))
        assertTrue(publishedBody.contains("admissionTicket = admissionTicket"))
        assertTrue(coreSignature.contains("admissionTicket: Long?"))
        assertTrue(coreBody.contains("stableKey = songKey"))
        assertTrue(coreBody.contains("operationId = operationId"))
    }

    @Test
    fun `stale core callback cannot recreate enrichment ownership after clear`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val coreBody = downloadManagerWorkflowBody(source, "completeCoreDownloadAndEnqueueEnrichment")
        val activeTaskIndex = coreBody.indexOf("status = DownloadStatus.DOWNLOADING")
        val finalAdmissionCheckIndex = coreBody.indexOf(
            "core 发布后清空代次已失效，跳过资产增强 operation 登记",
            startIndex = activeTaskIndex
        )
        val ensureOperationIndex = coreBody.indexOf(
            "val enrichmentOperationId = ensureCoreRecoveryOperation(",
            startIndex = activeTaskIndex
        )
        val statePersistIndex = coreBody.indexOf(
            "val enrichmentStatePersisted =",
            startIndex = ensureOperationIndex
        )
        val memoryOwnerIndex = coreBody.indexOf(
            "audioCancellation.markCoreCommittedOperation(enrichmentOperationId)",
            startIndex = statePersistIndex
        )
        val enqueueIndex = coreBody.indexOf(
            "assetEnrichmentCoordinator.tryEnqueue(",
            startIndex = memoryOwnerIndex
        )

        assertTrue(activeTaskIndex >= 0)
        assertTrue(finalAdmissionCheckIndex > activeTaskIndex)
        assertTrue(ensureOperationIndex > finalAdmissionCheckIndex)
        assertTrue(statePersistIndex > ensureOperationIndex)
        assertTrue(memoryOwnerIndex > statePersistIndex)
        assertTrue(enqueueIndex > memoryOwnerIndex)

        val rejectedStateBody = coreBody.substring(
            coreBody.indexOf("if (!enrichmentStatePersisted)", startIndex = statePersistIndex),
            memoryOwnerIndex
        )
        assertTrue(rejectedStateBody.contains("isEnrichmentAdmissionCurrent()"))
        assertTrue(rejectedStateBody.contains("state_rejected_after_clear"))
        assertTrue(
            rejectedStateBody.indexOf("state_rejected_after_clear") <
                rejectedStateBody.indexOf("资产增强 operation 未确认 ASSETS_ENRICHING")
        )

        val postOwnerBody = coreBody.substring(memoryOwnerIndex, enqueueIndex)
        assertTrue(postOwnerBody.contains("releaseEnrichmentMemoryOwnership()"))
        assertTrue(postOwnerBody.contains("memory_owner_registered"))
        assertFalse(coreBody.contains("publishOptimisticDownloadedSongs("))
    }

    @Test
    fun `missing persisted operation is rebuilt before asset enrichment`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val recoveryBody = methodBody(source, "ensureCoreRecoveryOperation")
        val stateProbeIndex = recoveryBody.indexOf(
            "DownloadExecutionRoomStore.state(context, preferredOperationId)"
        )
        val existingReturnIndex = recoveryBody.indexOf("return preferredOperationId")
        val upsertIndex = recoveryBody.indexOf("DownloadExecutionRoomStore.upsert(")

        assertTrue(stateProbeIndex >= 0)
        assertTrue(existingReturnIndex > stateProbeIndex)
        assertTrue(upsertIndex > existingReturnIndex)
        assertTrue(
            recoveryBody.substring(existingReturnIndex, upsertIndex)
                .contains("val recoveryOperationId = preferredOperationId")
        )
        assertTrue(recoveryBody.contains("state = \"CORE_COMMITTED\""))
    }

    @Test
    fun `finalized recovery reconciles the current artifact lease before publication`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val pendingBody = downloadManagerWorkflowBody(source, "recoverPendingAudioWritesFromRoot")
        val publishedBody = downloadManagerWorkflowBody(source, "recoverUnfinalizedPublishedAudioFromRoot")
        val leaseBody = downloadManagerWorkflowBody(source, "prepareFinalizedPublicationArtifactLease")
        val recoveryLeaseSource = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/recovery/" +
                "GlobalDownloadManagerRecoveryLease.kt"
        ).readText()
        val recoveryLeaseBody = methodBody(recoveryLeaseSource, "claimArtifactForRecovery")

        listOf(pendingBody, publishedBody).forEach { body ->
            val leaseIndex = body.indexOf("prepareFinalizedPublicationArtifactLease(")
            val publicationIndex = body.indexOf("publishFinalizedDownload(", leaseIndex)

            assertTrue(leaseIndex >= 0)
            assertTrue(publicationIndex > leaseIndex)
            assertTrue(
                body.substring(leaseIndex, publicationIndex + 800)
                    .contains("expectedArtifactLeaseId = publicationLease.leaseId")
            )
        }
        assertTrue(leaseBody.contains("claimArtifactForRecovery("))
        assertTrue(recoveryLeaseBody.contains("database.withTransaction"))
        assertTrue(recoveryLeaseBody.contains("managedDownloadArtifactCoordinator.claim("))
        assertTrue(recoveryLeaseBody.contains("finalizedPublicationRecoveryLeaseOwnerId("))
        assertTrue(recoveryLeaseBody.contains("leaseOwnerId = recoveryLeaseOwnerId"))
        assertTrue(recoveryLeaseBody.contains("allowFreshTransferReclaim = false"))
        assertTrue(recoveryLeaseBody.contains("allowPostCoreRecoveryReclaim = true"))
        assertTrue(
            recoveryLeaseBody.contains(
                "postCoreRecoveryPreviousLeaseId = request?.artifactLeaseId"
            )
        )
        assertTrue(
            recoveryLeaseBody.contains(
                "DownloadExecutionRoomStore.rebindArtifactLeaseForRecovery("
            )
        )
        assertTrue(recoveryLeaseBody.contains("database = database"))
        assertTrue(recoveryLeaseBody.contains("throw RecoveryArtifactLeaseRebindRejected()"))
        assertTrue(leaseBody.contains("finalizedPublicationLeaseOrNull()"))
        assertTrue(publishedBody.contains("currentLeaseIdsAnyRoot("))
        assertTrue(publishedBody.contains("finalizedPublicationRecoveryLeaseOwnerId("))
        assertTrue(publishedBody.contains("recoveryLeaseOwned = recoveryLeaseOwned"))
    }

    @Test
    fun `core artifact commit failure settles task and schedules in-process recovery`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()
        val coreBody = downloadManagerWorkflowBody(source, "completeCoreDownloadAndEnqueueEnrichment")
        val failureIndex = coreBody.indexOf("if (!artifactCommitted)")

        assertTrue(failureIndex >= 0)
        val failureBodyStart = coreBody.indexOf('{', startIndex = failureIndex)
        assertTrue(failureBodyStart > failureIndex)
        val failureBody = coreBody.substring(
            failureIndex,
            moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.bodyEnd(
                coreBody,
                failureBodyStart,
                "artifactCommitted branch"
            )
        )
        val settleIndex = failureBody.indexOf("settlePostCoreEnrichmentFailure(")
        val leaseReleaseIndex = failureBody.indexOf(
            "executionState.releaseArtifactLease(songKey, leaseId)"
        )
        val recoveryScheduleIndex = failureBody.indexOf("scheduleStartupArtifactRecovery(context)")
        val returnIndex = failureBody.lastIndexOf("return")

        assertTrue(settleIndex >= 0)
        assertTrue(failureBody.contains("operationId = recoveryOperationId"))
        assertTrue(failureBody.contains("errorCode = \"CORE_ARTIFACT_COMMIT_FAILED\""))
        assertTrue(failureBody.contains("scheduleRetry = false"))
        assertTrue(failureBody.contains("admissionTicket = admissionTicket"))
        assertTrue(failureBody.contains("coreAudioCommitted = true"))
        assertTrue(failureBody.contains("保留 core 音频"))
        assertTrue(leaseReleaseIndex > settleIndex)
        assertTrue(recoveryScheduleIndex > leaseReleaseIndex)
        assertTrue(returnIndex > recoveryScheduleIndex)
        // 失败分支拆进 publishCoreArtifact 后靠返回 null 结束入口，入口必须在 null 时立即退出
        assertTrue(failureBody.substring(returnIndex).startsWith("return null"))
        val entryBody = methodBody(
            sourceFamilyFile(
                "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/commit/" +
                    "GlobalDownloadManagerCoreCommit.kt"
            ).readText(),
            "completeCoreDownloadAndEnqueueEnrichment"
        )
        assertTrue(Regex("""publishCoreArtifact\([^)]*\)\s*\?:\s*return\b""").containsMatchIn(entryBody))
    }

    @Test
    fun `migration worker keeps durable credentials across interruption and clears them only after publish`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/storage/migration/" +
                "ManagedDownloadMigrationWorker.kt"
        ).readText()
        val workerBody = methodBody(source, "runMigration")
        val cancellationIndex = workerBody.indexOf("catch (error: CancellationException)")
        val terminalHelperBody = methodBody(source, "markTerminalRequestAndCompleteProcessing")

        assertTrue(workerBody.indexOf("checkpointStore.recordRequestIfCurrent(") >= 0)
        assertTrue(cancellationIndex >= 0)
        val cancellationBody = workerBody.substring(cancellationIndex)
        assertTrue(cancellationBody.contains("checkpointStore.markRequestRetryable("))
        assertTrue(cancellationBody.contains("markTerminalRequestAndCompleteProcessing("))
        assertTrue(terminalHelperBody.contains("checkpointStore.markRequestTerminal("))
        assertTrue(
            terminalHelperBody.indexOf("checkpointStore.markRequestTerminal(") <
                terminalHelperBody.indexOf("waitForRetry = false")
        )
        assertTrue(workerBody.contains("checkpointStore.clearCompletedAndRunIfCurrent("))
        assertTrue(
            workerBody.indexOf("checkpointStore.clearCompletedAndRunIfCurrent(") >
                workerBody.indexOf("scanLocalFilesAwait(")
        )
    }

    @Test
    fun `migration worker owns the progress session before collecting the shared flow`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/storage/migration/" +
                "ManagedDownloadMigrationWorker.kt"
        ).readText()
        val doWorkBody = methodBody(source, "doWork")
        val beginIndex = doWorkBody.indexOf("beginMigrationProgressSession(")
        val collectorIndex = doWorkBody.indexOf("val progressJob = launch")
        val collectIndex = doWorkBody.indexOf("migrationProgressFlow.collect")
        val endIndex = doWorkBody.indexOf("endMigrationProgressSession(")

        assertTrue(beginIndex >= 0)
        assertTrue(collectorIndex > beginIndex)
        assertTrue(collectIndex > collectorIndex)
        assertTrue(endIndex > collectorIndex)
    }

    @Test
    fun `old worker cannot release permission outside owner guarded completion`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/storage/migration/" +
                "ManagedDownloadMigrationWorker.kt"
        ).readText()
        val workerBody = methodBody(source, "runMigration")
        val completionIndex = workerBody.indexOf("clearCompletedAndRunIfCurrent(")
        val releaseIndex = workerBody.indexOf("releasePersistedDirectoryPermission(")

        assertTrue(completionIndex >= 0)
        assertTrue(releaseIndex > completionIndex)
    }

    @Test
    fun `replacement backup deletion reports its own cleanup progress`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/ManagedDownloadStorage.kt"
        ).readText()
        val body = methodBody(source, "cleanupMigrationReplacementBackups")
        val declarationStart = Regex(
            "internal\\s+suspend\\s+fun\\s+cleanupMigrationReplacementBackups\\("
        ).find(source)?.range?.first ?: -1
        val declarationEnd = source.indexOf('{', declarationStart)
        assertTrue(declarationStart >= 0 && declarationEnd > declarationStart)
        assertTrue(
            source.substring(declarationStart, declarationEnd)
                .contains("progressTracker: ManagedMigrationProgressReporter?")
        )
        assertTrue(body.contains("progressTracker?.startCleanup(total"))
        assertTrue(body.contains("progressTracker?.finishCleanup("))
    }

    @Test
    fun `new pending audio and metadata writes stay under the dedicated tmp child`() {
        val storageSource = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/ManagedDownloadStorage.kt"
        ).readText()
        val saveBody = methodBody(storageSource, "saveAudioFromTempBlocking")
        val pendingMetadataBody = methodBody(storageSource, "writePendingAudioMetadata")
        val fileWrite = methodBody(storageSource, "writePendingFileAudio")

        assertTrue(saveBody.contains("resolveTemporaryRoot("))
        assertTrue(saveBody.indexOf("audioCommitLocks[lockIndex].withLock") in 0 until saveBody.indexOf("writePendingFileAudio("))
        assertTrue(fileWrite.contains("resolveTemporaryRoot("))
        assertTrue(fileWrite.contains("fileBackend(temporaryRoot.dir)"))
        assertTrue(fileWrite.contains("pendingTarget = File(temporaryRoot.dir, pendingName)"))
        assertTrue(saveBody.contains("parent = temporaryRoot.tree"))
        assertFalse(saveBody.contains("fileBackend(root.dir)") || fileWrite.contains("fileBackend(root.dir)"))

        assertTrue(pendingMetadataBody.contains("resolveTemporaryRoot("))
        assertTrue(pendingMetadataBody.contains("root = temporaryRoot"))
        assertTrue(
            pendingMetadataBody.contains(
                "displayName = \"\$audioName\$PENDING_METADATA_SUFFIX\""
            )
        )
    }

    @Test
    fun `orphan pending metadata cannot index a same-name formal audio`() {
        val audio = StoredEntry(
            name = "song.mp3",
            reference = "content://downloads/audio/song.mp3",
            mediaUri = "content://downloads/audio/song.mp3",
            localFilePath = null,
            sizeBytes = 128L,
            lastModifiedMs = 1L
        )
        val pendingMetadataEntry = StoredEntry(
            name = "song.mp3.npmeta.pending.json",
            reference = "content://downloads/audio/song.mp3.npmeta.pending.json",
            mediaUri = "content://downloads/audio/song.mp3.npmeta.pending.json",
            localFilePath = null,
            sizeBytes = 32L,
            lastModifiedMs = 1L
        )
        val pendingMetadata = DownloadedAudioMetadata(
            stableKey = "netease:new",
            operationId = "operation-new",
            audioFileName = "song.mp3",
            downloadFinalized = false,
            artifactState = "COMMITTING"
        )

        val snapshot = ManagedDownloadSnapshotIndex.compose(
            audioEntries = listOf(audio),
            metadataEntries = listOf(pendingMetadataEntry),
            metadataByAudioName = mapOf(audio.name to pendingMetadata),
            coverEntries = emptyList(),
            lyricEntries = emptyList(),
            pendingMetadataByAudioName = mapOf(audio.name to pendingMetadata)
        )

        assertTrue(snapshot.metadataEntriesByAudioName.isEmpty())
        assertTrue(snapshot.audioEntriesWithoutMetadata.contains(audio))
        assertTrue(snapshot.audioEntriesByStableKey.isEmpty())
    }

    private fun methodBody(source: String, methodName: String): String {
        return moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.functionBody(
            source,
            methodName
        )
    }

}
