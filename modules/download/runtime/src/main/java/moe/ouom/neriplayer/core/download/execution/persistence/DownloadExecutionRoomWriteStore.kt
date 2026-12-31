package moe.ouom.neriplayer.core.download.execution.persistence

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.execution.persistence.batch.DownloadExecutionRoomBatchStore
import android.content.Context
import androidx.room.withTransaction
import java.util.UUID
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.execution.retry.isAutomaticDownloadRetryExhausted
import moe.ouom.neriplayer.core.download.execution.retry.isRetryDeadlineReady
import moe.ouom.neriplayer.core.download.execution.retry.planDownloadRetry
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.dao.DownloadOperationDao
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchEntity
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberTerminal
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchState
import moe.ouom.neriplayer.data.local.database.entity.DownloadOperationEntity
import moe.ouom.neriplayer.data.local.database.entity.DownloadOperationHeaderRow
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.execution.DownloadOperationState
import moe.ouom.neriplayer.data.model.download.normalizeDownloadOperationId
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

private const val TAG = "DownloadExecutionRoomStore"

internal fun canStartBatchForCurrentNetworkImpl(
    batch: DownloadBatchEntity,
    currentNetworkGeneration: Long?
): Boolean {
    if (batch.stateBits and DownloadBatchState.CLEARING != 0) return false
    val hasMobileDataAllowance =
        batch.stateBits and DownloadBatchState.USER_MOBILE_ALLOWED != 0
    if (hasMobileDataAllowance) {
        // 许可属于这批任务，网络重新连接或进程重启不能撤销用户已确认的继续意图
        if (currentNetworkGeneration != null && currentNetworkGeneration < 0L) return false
    }
    if (batch.stateBits and DownloadBatchState.NETWORK_WAIT != 0) return false
    return true
}

internal class DownloadExecutionRoomWriteStore(
    private val access: DownloadExecutionRoomAccess,
    private val networkPolicyCache: DownloadExecutionNetworkPolicyCache,
    private val batches: DownloadExecutionRoomBatchStore
) {
    /** 返回真正存下来的请求。任务已经在的话，有几项以存着的为准，和传进来的不一定一样 */
    internal suspend fun upsertImpl(
        context: Context,
        request: DownloadExecutionRequest,
        state: String,
        queueOrder: Int = 0,
        createdAtMs: Long? = null,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): DownloadExecutionRequest {
        val (stored, storedAtMs) = database.withTransaction {
            val requestedCreatedAtMs = createdAtMs ?: System.currentTimeMillis()
            val song = request.song
            val dao = database.downloadOperationDao()
            val existingHeader = dao.findHeader(request.operationId)
            val payloadUpdatedAtMs = nextPayloadUpdatedAt(
                previousUpdatedAtMs = existingHeader?.updatedAtMs,
                requestedAtMs = requestedCreatedAtMs
            )
            val existing = existingHeader?.let { header ->
                readSourceHintJson(dao, header)?.let { sourceHintJson ->
                    header.toEntity(sourceHintJson)
                }
            }
            val restartForNewAttempt = shouldRestartOperation(
                existingState = existingHeader?.state,
                requestedState = state,
                userInitiated = request.userInitiated
            )
            val existingRequest = existing?.let(access::requestFromEntity)
            val preservedBatchId = request.batchId ?: existingRequest?.batchId ?: existingHeader?.batchId
            val preservedBatchGeneration = request.batchGeneration
                ?: existingRequest?.batchGeneration
                ?: existingHeader?.batchGeneration
            val effectiveUserInitiated = request.userInitiated ||
                existingRequest?.userInitiated == true
            val batchAllowsMobile = preservedBatchId?.let { batchId ->
                preservedBatchGeneration?.let { generation ->
                    database.downloadBatchDao().findBatch(batchId, generation)
                        ?.stateBits?.and(DownloadBatchState.USER_MOBILE_ALLOWED) == DownloadBatchState.USER_MOBILE_ALLOWED
                }
            } == true
            val wifiOnly = !effectiveUserInitiated && (request.wifiOnly || existingRequest?.wifiOnly == true)
            val requestWithMonotonicIntent = request.copy(
                // 迟到的排队快照不能撤销执行器已经绑定的代次
                attemptId = maxOf(request.attemptId ?: 0L, existingRequest?.attemptId ?: 0L)
                    .takeIf { it > 0L },
                userInitiated = effectiveUserInitiated,
                requiresFreshTransfer = request.requiresFreshTransfer ||
                    existingRequest?.requiresFreshTransfer == true,
                // 手里的请求可能是用户重新选音质之前读的。要换音质只走 changeQueuedDownloadQuality
                downloadAudioQuality = existingRequest?.downloadAudioQuality ?: request.downloadAudioQuality,
                requiresWifiNetwork = wifiOnly || (request.requiresWifiNetwork && !batchAllowsMobile),
                wifiOnly = wifiOnly
            )
            val persistedRequest = when {
                restartForNewAttempt -> requestWithMonotonicIntent.copy(
                    artifactLeaseId = UUID.randomUUID().toString(),
                    batchId = preservedBatchId,
                    batchGeneration = preservedBatchGeneration
                )
                existingRequest != null -> requestWithMonotonicIntent.copy(
                    artifactLeaseId = existingRequest.artifactLeaseId,
                    batchId = preservedBatchId,
                    batchGeneration = preservedBatchGeneration
                )
                else -> requestWithMonotonicIntent
            }
            dao.upsert(
                DownloadOperationEntity(
                    operationId = request.operationId,
                    stableKey = song.stableKey(),
                    libraryId = ManagedDownloadStorage.currentSnapshotCacheKey(context),
                    // 重新排队不能把已有 operation 的持久状态倒退
                    state = if (restartForNewAttempt) state else existingHeader?.state ?: state,
                    queueOrder = if (queueOrder == 0) {
                        existingHeader?.queueOrder ?: 0
                    } else {
                        queueOrder
                    },
                    sourceHintJson = requestToJson(persistedRequest).toString(),
                    stagingDirName = request.operationId,
                    bytesWritten = existingHeader?.bytesWritten ?: 0L,
                    totalBytes = existingHeader?.totalBytes,
                    resumeJson = readResumeJson(dao, existingHeader),
                    retryCount = existingHeader?.retryCount ?: 0,
                    // 更新载荷不能清掉持久重试期限，只有明确重开任务才能重置
                    nextRetryAtMs = existingHeader?.nextRetryAtMs?.takeUnless { restartForNewAttempt },
                    lastErrorCode = existingHeader?.lastErrorCode,
                    stopRequestedByUser = if (restartForNewAttempt) {
                        false
                    } else {
                        existingHeader?.stopRequestedByUser ?: false
                    },
                    createdAtMs = existingHeader?.createdAtMs ?: requestedCreatedAtMs,
                    updatedAtMs = payloadUpdatedAtMs,
                    hostProcessToken = existingHeader?.hostProcessToken,
                    hostAdmittedAtMs = existingHeader?.hostAdmittedAtMs,
                    batchId = persistedRequest.batchId,
                    batchGeneration = persistedRequest.batchGeneration
                )
            )
            persistedRequest to payloadUpdatedAtMs
        }
        networkPolicyCache.putPersisted(
            request.operationId,
            DownloadExecutionNetworkPolicyCache.CachedNetworkPolicy(stored.requiresWifiNetwork, storedAtMs)
        )
        return stored
    }

    /**
     * 停掉的任务交给自动下载：改回仅 WIFI，并脱离原批次
     *
     * 流量许可记在批次上，任务还属于批次的话，下一次写入又会变回允许流量
     * 批次成员不改：成员按 operationId 等这首歌完成，标成取消反而会挡住它的收尾
     */
    internal suspend fun releaseStoppedOperationToWifiImpl(
        context: Context,
        request: DownloadExecutionRequest,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ) {
        val wifiRequest = request.copy(
            requiresWifiNetwork = true,
            wifiOnly = true,
            userInitiated = false,
            batchId = null,
            batchGeneration = null
        )
        val persistedNetworkPolicy = database.withTransaction {
            val dao = database.downloadOperationDao()
            val header = dao.findHeader(request.operationId) ?: return@withTransaction null
            val updatedAtMs = nextPayloadUpdatedAt(previousUpdatedAtMs = header.updatedAtMs)
            val released = dao.leaveBatch(
                operationId = request.operationId,
                states = listOf("STOPPED"),
                sourceHintJson = requestToJson(wifiRequest).toString(),
                updatedAtMs = updatedAtMs
            )
            if (released == 0) return@withTransaction null
            DownloadExecutionNetworkPolicyCache.CachedNetworkPolicy(requiresWifiNetwork = true, updatedAtMs = updatedAtMs)
        } ?: return
        networkPolicyCache.putPersisted(request.operationId, persistedNetworkPolicy)
    }

    internal suspend fun updateStateImpl(
        context: Context,
        operationId: String,
        state: String,
        errorCode: String? = null,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis(),
        expectedAttemptId: Long? = null,
        retryNotBeforeMs: Long? = null
    ): Boolean {
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            val current = dao.findHeader(operationId) ?: return@withTransaction false
            val request = if (expectedAttemptId != null) {
                access.readRequestFromHeader(dao, current).request
                    ?: return@withTransaction false
            } else null
            if (expectedAttemptId != null && request?.attemptId != expectedAttemptId) {
                NPLogger.d(
                    TAG,
                    "忽略旧代次的下载状态回写: operationId=$operationId, requested=$state, " +
                        "expectedAttempt=$expectedAttemptId, currentAttempt=${request?.attemptId}"
                )
                return@withTransaction false
            }
            val nextState = resolveDownloadOperationState(current.state, state)
                ?: return@withTransaction false.also {
                    NPLogger.d(TAG, "下载状态不允许变更: operationId=$operationId, ${current.state} -> $state, error=$errorCode")
                }
            val settlesBatchCompletion = nextState == DownloadOperationState.COMPLETED.wireName ||
                nextState == DownloadOperationState.FINALIZED.wireName
            if (nextState == current.state) {
                if (!current.stopRequestedByUser && settlesBatchCompletion) {
                    batches.markMembersCompletedForOperationInTransaction(
                        database = database,
                        operationId = operationId,
                        stableKey = current.stableKey,
                        attemptId = null
                    )
                }
                return@withTransaction !current.stopRequestedByUser
            }
            if (nextState == DownloadOperationState.RETRYABLE.wireName) {
                val retryPlan = planDownloadRetry(
                    currentRetryCount = current.retryCount,
                    errorCode = errorCode,
                    nowMs = nowMs
                )
                if (isAutomaticDownloadRetryExhausted(errorCode, retryPlan.retryCount)) {
                    NPLogger.w(TAG, "下载自动重试次数用尽: operationId=$operationId, retryCount=${retryPlan.retryCount}, error=$errorCode")
                    val changed = dao.transitionState(
                        operationId, listOf(current.state), "INVALID", nowMs,
                        "${errorCode}_RETRY_EXHAUSTED"
                    ) > 0
                    if (changed) {
                        // 失败终态和批次计数一起提交，重启后不能再调度这一代任务
                        batches.markBatchMembersForOperationImpl(
                            context, operationId, current.stableKey, expectedAttemptId,
                            DownloadBatchMemberTerminal.FAILED, database = database, nowMs = nowMs
                        )
                        dao.deleteHostAdmission(operationId)
                    }
                    return@withTransaction changed
                }
                NPLogger.d(
                    TAG,
                    "下载等待重试: operationId=$operationId, from=${current.state}, retryCount=${retryPlan.retryCount}, " +
                        "retryInMs=${retryPlan.nextRetryAtMs?.minus(nowMs)}, notBefore=$retryNotBeforeMs, error=$errorCode"
                )
                return@withTransaction dao.transitionToRetryable(
                    operationId = operationId,
                    expectedStates = listOf(current.state),
                    expectedRetryCount = current.retryCount,
                    expectedUpdatedAtMs = current.updatedAtMs,
                    retryCount = retryPlan.retryCount,
                    nextRetryAtMs = retryNotBeforeMs?.let { maxOf(retryPlan.nextRetryAtMs ?: nowMs, it) }
                        ?: retryPlan.nextRetryAtMs,
                    updatedAtMs = nowMs,
                    errorCode = errorCode
                ) > 0
            }
            val changed = dao.transitionState(
                operationId = operationId,
                expectedStates = listOf(current.state),
                state = nextState,
                updatedAtMs = nowMs,
                errorCode = errorCode
            ) > 0
            NPLogger.d(TAG, "下载状态变更: operationId=$operationId, ${current.state} -> $nextState, changed=$changed, error=$errorCode")
            if (changed && settlesBatchCompletion) {
                // 最终 operation 和批次成员必须原子落库，避免进程恰好在
                // UI 异步终态回写前退出后留下永久待处理成员
                batches.markMembersCompletedForOperationInTransaction(
                    database = database,
                    operationId = operationId,
                    stableKey = current.stableKey,
                    attemptId = null
                )
            }
            changed
        }
    }

    internal suspend fun markAlreadyDownloadedCompletedImpl(
        context: Context,
        operationId: String,
        stableKey: String,
        expectedAttemptId: Long? = null,
        errorCode: String = "DOWNLOAD_ALREADY_PRESENT",
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val normalizedOperationId = normalizeDownloadOperationId(operationId) ?: return false
        val normalizedStableKey = stableKey.trim().takeIf(String::isNotBlank) ?: return false
        val normalizedExpectedAttemptId = expectedAttemptId?.takeIf { it > 0L }
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            val header = dao.findHeader(normalizedOperationId)
                ?: return@withTransaction false
            if (
                header.stableKey != normalizedStableKey ||
                    header.stopRequestedByUser
            ) {
                return@withTransaction false
            }
            if (
                header.state == DownloadOperationState.COMPLETED.wireName ||
                    header.state == DownloadOperationState.FINALIZED.wireName
            ) {
                val request = access.readRequestFromHeader(dao, header).request
                if (
                    request?.song?.stableKey() == normalizedStableKey &&
                        (normalizedExpectedAttemptId == null ||
                            request.attemptId == null ||
                            request.attemptId == normalizedExpectedAttemptId)
                ) {
                    batches.markMembersCompletedForOperationInTransaction(
                        database = database,
                        operationId = normalizedOperationId,
                        stableKey = normalizedStableKey,
                        attemptId = request.attemptId ?: normalizedExpectedAttemptId
                    )
                    // 终态 operation 不再需要占用宿主准入；即使是旧进程留下的
                    // handoff 记录也要在本事务内释放，避免新任务等待租约过期
                    dao.deleteHostAdmission(normalizedOperationId)
                    return@withTransaction true
                }
                return@withTransaction false
            }
            if (header.state !in DIRECT_CACHED_COMPLETION_SOURCE_STATES) {
                return@withTransaction false
            }
            val decoded = access.readRequestFromHeader(dao, header)
            val request = decoded.request ?: run {
                if (decoded.payloadWasRead) {
                    invalidateMalformedPayloadInTransaction(database, header)
                }
                return@withTransaction false
            }
            if (
                request.song.stableKey() != normalizedStableKey ||
                    normalizedExpectedAttemptId != null &&
                        request.attemptId != null &&
                        request.attemptId != normalizedExpectedAttemptId
            ) {
                return@withTransaction false
            }
            val nextState = resolveDownloadOperationState(
                currentState = header.state,
                requestedState = DownloadOperationState.COMPLETED.wireName
            ) ?: return@withTransaction false
            val changed = dao.transitionDirectCachedStateAtVersion(
                operationId = normalizedOperationId,
                stableKey = normalizedStableKey,
                expectedStates = listOf(header.state),
                expectedUpdatedAtMs = header.updatedAtMs,
                state = nextState,
                updatedAtMs = nowMs,
                errorCode = errorCode
            ) > 0
            if (!changed) {
                val settledState = dao.findState(normalizedOperationId)
                if (settledState in setOf(
                    DownloadOperationState.COMPLETED.wireName,
                    DownloadOperationState.FINALIZED.wireName
                )) {
                    dao.deleteHostAdmission(normalizedOperationId)
                    return@withTransaction true
                }
                return@withTransaction false
            }
            batches.markMembersCompletedForOperationInTransaction(
                database = database,
                operationId = normalizedOperationId,
                stableKey = normalizedStableKey,
                attemptId = request.attemptId ?: normalizedExpectedAttemptId
            )
            // 收口成功后立即释放旧宿主准入，下一首可以马上补位
            dao.deleteHostAdmission(normalizedOperationId)
            true
        }
    }

    internal suspend fun reopenCorePublicationRecoveryImpl(
        context: Context,
        operationId: String,
        stableKey: String,
        errorCode: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean {
        val normalizedKey = stableKey.trim().takeIf(String::isNotBlank) ?: return false
        if (operationId.isBlank()) return false
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            val header = dao.findHeader(operationId) ?: return@withTransaction false
            if (
                header.stableKey != normalizedKey ||
                    header.stopRequestedByUser ||
                    header.state !in setOf("COMPLETED", "FINALIZED")
            ) {
                return@withTransaction false
            }
            dao.transitionState(
                operationId = operationId,
                expectedStates = listOf(header.state),
                state = "DEGRADED_COMPLETE",
                updatedAtMs = System.currentTimeMillis(),
                errorCode = errorCode
            ) > 0
        }
    }

    internal suspend fun reopenMissingPostCoreArtifactForFreshTransferImpl(
        context: Context,
        operationId: String,
        stableKey: String,
        expectedAttemptId: Long?,
        errorCode: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean {
        val normalizedKey = stableKey.trim().takeIf(String::isNotBlank) ?: return false
        if (operationId.isBlank()) return false
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            val header = dao.findHeader(operationId) ?: return@withTransaction false
            if (
                header.stableKey != normalizedKey ||
                    header.stopRequestedByUser ||
                    header.state !in MISSING_POST_CORE_ARTIFACT_REOPEN_STATES
            ) {
                return@withTransaction false
            }
            val request = access.readRequestFromHeader(dao, header).request
                ?: return@withTransaction false
            if (
                request.song.stableKey() != normalizedKey ||
                    expectedAttemptId != null && request.attemptId != expectedAttemptId
            ) {
                return@withTransaction false
            }
            dao.transitionState(
                operationId = operationId,
                expectedStates = MISSING_POST_CORE_ARTIFACT_REOPEN_STATES,
                state = "RUNNING",
                updatedAtMs = System.currentTimeMillis(),
                errorCode = errorCode
            ) > 0
        }
    }

    internal suspend fun markScheduleRejectedRetryableImpl(
        context: Context,
        operationId: String,
        stableKey: String,
        errorCode: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val normalizedKey = stableKey.trim().takeIf(String::isNotBlank) ?: return false
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            val current = dao.findHeader(operationId) ?: return@withTransaction false
            if (
                current.stableKey != normalizedKey ||
                    current.stopRequestedByUser ||
                    current.state !in REUSABLE_OPERATION_STATES
            ) {
                return@withTransaction false
            }
            if (current.state == DownloadOperationState.RETRYABLE.wireName) {
                return@withTransaction true
            }
            val retryPlan = planDownloadRetry(
                currentRetryCount = current.retryCount,
                errorCode = errorCode,
                nowMs = nowMs
            )
            dao.transitionToRetryable(
                operationId = operationId,
                expectedStates = listOf(current.state),
                expectedRetryCount = current.retryCount,
                expectedUpdatedAtMs = current.updatedAtMs,
                retryCount = retryPlan.retryCount,
                nextRetryAtMs = retryPlan.nextRetryAtMs,
                updatedAtMs = nowMs,
                errorCode = errorCode
            ) > 0
        }
    }

    internal suspend fun markWaitingForStorageMutationImpl(
        context: Context,
        operationId: String,
        errorCode: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean {
        // 复用带 CAS 的统一状态机，不能让空间等待把已经提交的核心文件降级
        return updateStateImpl(
            context = context,
            operationId = operationId,
            state = WAITING_STORAGE_MUTATION_OPERATION_STATE,
            errorCode = errorCode,
            database = database
        )
    }

    internal suspend fun promoteWaitingStorageMutationImpl(
        context: Context,
        operationId: String,
        stableKey: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean {
        val normalizedKey = stableKey.trim().takeIf(String::isNotBlank) ?: return false
        val libraryId = currentLibraryId(context)
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            val header = dao.findHeader(operationId) ?: return@withTransaction false
            if (
                header.stableKey != normalizedKey ||
                    header.state != WAITING_STORAGE_MUTATION_OPERATION_STATE ||
                    header.stopRequestedByUser
            ) {
                return@withTransaction false
            }
            val decoded = access.readRequestFromHeader(dao, header)
            val request = decoded.request ?: run {
                if (decoded.payloadWasRead) {
                    invalidateMalformedPayloadInTransaction(database, header)
                }
                return@withTransaction false
            }
            if (request.song.stableKey() != normalizedKey) {
                invalidateMalformedPayloadInTransaction(database, header)
                return@withTransaction false
            }
            dao.promoteWaitingStorageMutation(
                operationId = operationId,
                libraryId = libraryId,
                stableKey = normalizedKey,
                updatedAtMs = System.currentTimeMillis()
            ) > 0
        }
    }

    internal suspend fun markStagingPreparedImpl(
        context: Context,
        operationId: String,
        stableKey: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean {
        val normalizedKey = stableKey.trim().takeIf(String::isNotBlank) ?: return false
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            val header = dao.findHeader(operationId) ?: return@withTransaction false
            if (header.stableKey != normalizedKey) return@withTransaction false
            val request = access.readRequestFromHeader(dao, header).request ?: return@withTransaction false
            if (request.song.stableKey() != normalizedKey) return@withTransaction false
            if (request.preserveStaging) return@withTransaction true
            dao.updateRequestPayload(
                operationId = operationId,
                stableKey = normalizedKey,
                sourceHintJson = requestToJson(
                    request.copy(preserveStaging = true)
                ).toString(),
                updatedAtMs = nextPayloadUpdatedAt(
                    previousUpdatedAtMs = header.updatedAtMs
                )
            ) > 0
        }
    }

    internal suspend fun rebindArtifactLeaseForRecoveryImpl(
        context: Context,
        operationId: String,
        stableKey: String,
        expectedArtifactLeaseId: String,
        recoveryArtifactLeaseId: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean {
        val normalizedOperationId = operationId.trim().takeIf(String::isNotBlank) ?: return false
        val normalizedKey = stableKey.trim().takeIf(String::isNotBlank) ?: return false
        val normalizedExpectedLeaseId = expectedArtifactLeaseId
            .trim()
            .takeIf(String::isNotBlank)
            ?: return false
        val normalizedRecoveryLeaseId = recoveryArtifactLeaseId
            .trim()
            .takeIf(String::isNotBlank)
            ?: return false
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            val header = dao.findHeader(normalizedOperationId) ?: return@withTransaction false
            if (
                header.stableKey != normalizedKey ||
                    header.stopRequestedByUser ||
                    header.state !in ARTIFACT_LEASE_RECOVERY_REBIND_STATES
            ) {
                return@withTransaction false
            }
            val decoded = access.readRequestFromHeader(dao, header)
            val request = decoded.request ?: run {
                if (decoded.payloadWasRead) {
                    invalidateMalformedPayloadInTransaction(database, header)
                }
                return@withTransaction false
            }
            if (request.song.stableKey() != normalizedKey) {
                invalidateMalformedPayloadInTransaction(database, header)
                return@withTransaction false
            }
            if (request.artifactLeaseId == normalizedRecoveryLeaseId) {
                return@withTransaction true
            }
            if (request.artifactLeaseId != normalizedExpectedLeaseId) {
                return@withTransaction false
            }
            dao.updateRequestPayload(
                operationId = normalizedOperationId,
                stableKey = normalizedKey,
                sourceHintJson = requestToJson(
                    request.copy(artifactLeaseId = normalizedRecoveryLeaseId)
                ).toString(),
                updatedAtMs = nextPayloadUpdatedAt(
                    previousUpdatedAtMs = header.updatedAtMs
                )
            ) > 0
        }
    }

    internal suspend fun promoteUserInitiatedOperationImpl(
        context: Context,
        operationId: String,
        stableKey: String,
        requiresWifiNetwork: Boolean?,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): DownloadExecutionRequest? {
        val normalizedOperationId = operationId.trim().takeIf(String::isNotBlank) ?: return null
        val normalizedKey = stableKey.trim().takeIf(String::isNotBlank) ?: return null
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            val header = dao.findHeader(normalizedOperationId) ?: return@withTransaction null
            if (
                header.stableKey != normalizedKey ||
                    header.state !in IN_FLIGHT_OPERATION_STATES + REUSABLE_OPERATION_STATES +
                        WAITING_STORAGE_MUTATION_OPERATION_STATE ||
                    header.stopRequestedByUser
            ) {
                return@withTransaction null
            }
            val decoded = access.readRequestFromHeader(dao, header)
            val request = decoded.request ?: run {
                if (decoded.payloadWasRead) {
                    invalidateMalformedPayloadInTransaction(database, header)
                }
                return@withTransaction null
            }
            if (request.song.stableKey() != normalizedKey) {
                invalidateMalformedPayloadInTransaction(database, header)
                return@withTransaction null
            }
            if (request.userInitiated) return@withTransaction request
            val updatedAtMs = nextPayloadUpdatedAt(previousUpdatedAtMs = header.updatedAtMs)
            if (request.wifiOnly) {
                return@withTransaction takeOverWifiOnlyRequest(
                    context, dao, header, request, requiresWifiNetwork, updatedAtMs
                )
            }
            val promoted = request.copy(userInitiated = true)
            dao.updateRequestPayload(
                operationId = normalizedOperationId,
                stableKey = normalizedKey,
                sourceHintJson = requestToJson(promoted).toString(),
                updatedAtMs = updatedAtMs
            ).takeIf { it > 0 }?.let { promoted }
        }
    }

    /**
     * 自动下载的 WIFI 限制不是用户选的，用户接手时按这次下载确认过的网络重新决定
     *
     * 还没开始的任务要离开恢复批次：批次在等网络时，里面的任务都不会被选中
     */
    private suspend fun takeOverWifiOnlyRequest(
        context: Context,
        dao: DownloadOperationDao,
        header: DownloadOperationHeaderRow,
        request: DownloadExecutionRequest,
        requiresWifiNetwork: Boolean?,
        updatedAtMs: Long
    ): DownloadExecutionRequest? {
        val leavesBatch = header.state in REUSABLE_OPERATION_STATES
        val taken = request.copy(
            userInitiated = true,
            wifiOnly = false,
            requiresWifiNetwork = requiresWifiNetwork
                ?: context.currentDownloadNetworkTypeOrNull().let { it == null || it == TrafficNetworkType.WIFI },
            batchId = request.batchId.takeUnless { leavesBatch },
            batchGeneration = request.batchGeneration.takeUnless { leavesBatch }
        )
        val payload = requestToJson(taken).toString()
        val updated = if (leavesBatch) {
            dao.leaveBatch(request.operationId, REUSABLE_OPERATION_STATES, payload, updatedAtMs)
        } else {
            dao.updateRequestPayload(request.operationId, header.stableKey, payload, updatedAtMs)
        }
        if (updated <= 0) return null
        networkPolicyCache.put(request.operationId, taken.requiresWifiNetwork, updatedAtMs)
        return taken
    }

    internal suspend fun ensureAttemptIdImpl(
        context: Context,
        operationId: String,
        stableKey: String,
        attemptId: Long,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean {
        val normalizedKey = stableKey.trim().takeIf(String::isNotBlank) ?: return false
        if (operationId.isBlank() || attemptId <= 0L) return false
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            val header = dao.findHeader(operationId) ?: return@withTransaction false
            ensureAttemptIdInTransaction(dao, header, normalizedKey, attemptId)
        }
    }

    internal suspend fun ensureAttemptIds(
        entries: List<ProgressEntry>,
        attemptIds: Map<String, Long>,
        database: NeriUserDataDatabase,
        isCurrent: () -> Boolean
    ) {
        val pending = entries.filter { it.request.attemptId == null }
        for (page in pending.chunked(access.OPERATION_QUERY_PAGE_SIZE)) {
            if (!tryBindAttempts(database, page, attemptIds, isCurrent)) return
        }
    }

    /** 整页一个事务，出错时逐条重试，一条坏记录不会连累同页的其他下载；返回 false 表示清空已经开始 */
    private suspend fun tryBindAttempts(
        database: NeriUserDataDatabase,
        page: List<ProgressEntry>,
        attemptIds: Map<String, Long>,
        isCurrent: () -> Boolean
    ): Boolean = try {
        database.withTransaction {
            isCurrent().also { current -> if (current) bindAttemptPage(database, page, attemptIds) }
        }
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w(TAG, "补写下载 attemptId 失败，保留卡片恢复: count=${page.size}", error)
        page.size == 1 || page.all { tryBindAttempts(database, listOf(it), attemptIds, isCurrent) }
    }

    private suspend fun bindAttemptPage(
        database: NeriUserDataDatabase,
        page: List<ProgressEntry>,
        attemptIds: Map<String, Long>
    ) {
        val dao = database.downloadOperationDao()
        val headers = dao.findAllHeadersByOperationIds(page.map { it.request.operationId })
            .associateBy { it.operationId }
        val batchesInPage = mutableMapOf<Pair<String, Long>, Boolean>()
        for (entry in page) {
            val expected = entry.request
            val key = expected.song.stableKey()
            val attemptId = attemptIds[key]?.takeIf { it > 0L } ?: continue
            val header = headers[expected.operationId] ?: continue
            if (header.updatedAtMs != entry.updatedAtMs || header.state != entry.state ||
                header.stopRequestedByUser != entry.stopRequestedByUser ||
                header.batchId != expected.batchId || header.batchGeneration != expected.batchGeneration
            ) continue
            val batchId = expected.batchId
            val generation = expected.batchGeneration
            if (batchId != null && generation != null) {
                val available = batchesInPage.getOrPut(batchId to generation) {
                    val batch = database.downloadBatchDao().findBatch(batchId, generation)
                    batch != null && batch.stateBits and (DownloadBatchState.CLEARING or DownloadBatchState.CANCELLED) == 0
                }
                if (!available) continue
            }
            ensureAttemptIdInTransaction(dao, header, key, attemptId, expected)
        }
    }

    private suspend fun ensureAttemptIdInTransaction(
        dao: DownloadOperationDao,
        header: DownloadOperationHeaderRow,
        stableKey: String,
        attemptId: Long,
        expected: DownloadExecutionRequest? = null
    ): Boolean {
        if (header.stableKey != stableKey) return false
        val request = access.readRequestFromHeader(dao, header).request ?: return false
        if (request.song.stableKey() != stableKey) return false
        if (request.attemptId == attemptId) return true
        if (request.attemptId?.takeIf { it > 0L } != null) return false
        if (expected != null && (request.artifactLeaseId != expected.artifactLeaseId ||
            request.batchId != expected.batchId || request.batchGeneration != expected.batchGeneration)
        ) return false
        return dao.updateRequestPayload(
            operationId = header.operationId,
            stableKey = stableKey,
            sourceHintJson = requestToJson(request.copy(attemptId = attemptId)).toString(),
            updatedAtMs = nextPayloadUpdatedAt(previousUpdatedAtMs = header.updatedAtMs)
        ) > 0
    }

    private fun denyStart(operationId: String, reason: String): Boolean {
        NPLogger.d(TAG, "下载暂不能开始执行: operationId=$operationId, reason=$reason")
        return false
    }

    internal suspend fun tryStartImpl(
        context: Context,
        operationId: String,
        allowExistingRunning: Boolean = false,
        currentNetworkGeneration: Long? = null,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            var target = dao.findHeader(operationId) ?: return@withTransaction denyStart(operationId, "记录不存在")
            if (target.libraryId != currentLibraryId(context)) {
                if (
                    target.stopRequestedByUser ||
                        target.state !in ACTIVE_OPERATION_STATES
                ) {
                    return@withTransaction denyStart(operationId, "属于其他下载目录且状态为 ${target.state}")
                }
                val rebound = dao.rehomeOperationLibrary(
                    operationId = operationId,
                    stableKey = target.stableKey,
                    libraryId = currentLibraryId(context),
                    states = listOf(target.state),
                    updatedAtMs = System.currentTimeMillis()
                ) > 0
                if (!rebound) return@withTransaction denyStart(operationId, "改绑到当前下载目录失败")
                target = dao.findHeader(operationId) ?: return@withTransaction false
            }
            if (target.stopRequestedByUser) return@withTransaction denyStart(operationId, "用户已停止")
            if (
                target.state == DownloadOperationState.RETRYABLE.wireName &&
                    !isRetryDeadlineReady(target.nextRetryAtMs, nowMs)
            ) {
                return@withTransaction denyStart(operationId, "未到重试时间，还差 ${target.nextRetryAtMs?.minus(nowMs)}ms")
            }
            val expectedStates = buildList {
                add("PENDING_QUEUE")
                add("QUEUED")
                add("RETRYABLE")
                if (allowExistingRunning) {
                    addAll(INTERRUPTED_DOWNLOAD_OPERATION_STATES)
                }
            }
            if (target.state !in expectedStates) return@withTransaction denyStart(operationId, "状态为 ${target.state}")
            if (access.hasOtherValidWaitingStorageMutation(database, target)) {
                return@withTransaction denyStart(operationId, "同一歌曲有任务在等待下载目录变更")
            }
            val batchId = target.batchId
            val batchGeneration = target.batchGeneration
            if (batchId != null || batchGeneration != null) {
                if (batchId == null || batchGeneration == null) {
                    return@withTransaction denyStart(operationId, "批次信息不完整")
                }
                val batch = database.downloadBatchDao()
                    .findBatch(batchId, batchGeneration)
                    ?: return@withTransaction denyStart(operationId, "所属批次已不存在: $batchId")
                // 网络代际和 RUNNING 转换必须在同一事务内检查，避免旧确认越过新等待态
                if (!canStartBatchForCurrentNetworkImpl(batch, currentNetworkGeneration)) {
                    return@withTransaction denyStart(operationId, "所属批次在等待网络或正在清空: stateBits=${batch.stateBits}")
                }
            }

            if (!winsExecutionClaim(database, dao, target, operationId)) {
                return@withTransaction denyStart(operationId, "同一歌曲的另一个任务优先")
            }
            if (target.state in DURABLE_CORE_EXECUTION_STATES) {
                return@withTransaction true
            }
            dao.transitionState(
                operationId = operationId,
                expectedStates = expectedStates,
                state = "RUNNING",
                updatedAtMs = System.currentTimeMillis(),
                errorCode = null
            ) > 0
        }
    }

    private suspend fun winsExecutionClaim(
        database: NeriUserDataDatabase,
        dao: DownloadOperationDao,
        target: DownloadOperationHeaderRow,
        operationId: String
    ): Boolean {
        val contenders = dao.findAllHeadersByStableKey(
            libraryId = target.libraryId,
            stableKey = target.stableKey,
            states = EXECUTION_CONVERGENCE_STATES
        ).filterNot(DownloadOperationHeaderRow::stopRequestedByUser)
        val validContenders = buildList {
            for (header in contenders) {
                val decoded = access.readRequestFromHeader(dao, header)
                val request = decoded.request
                if (request == null) {
                    if (decoded.payloadWasRead) {
                        invalidateMalformedPayloadInTransaction(database, header)
                    }
                } else {
                    add(header to request)
                }
            }
        }
        val leasedIds = validContenders
            .map { (entity, _) -> entity.libraryId }
            .distinct()
            .mapNotNull { libraryId ->
                database.managedDownloadArtifactDao()
                    .find(libraryId, target.stableKey)
                    ?.leaseId
            }
            .toSet()
        val winner = validContenders.maxWithOrNull(
            compareBy<Pair<DownloadOperationHeaderRow, DownloadExecutionRequest>> { (_, request) ->
                request.artifactLeaseId in leasedIds
            }.thenBy { (header, _) -> executionConvergencePriority(header.state) }
                .thenBy { (header, _) -> header.updatedAtMs }
                .thenBy { (header, _) -> header.createdAtMs }
                .thenBy { (header, _) -> header.operationId }
        ) ?: return false

        if (winner.first.operationId != operationId) {
            // 另一个宿主可能正在收尾。此时不能把刚排队的替代请求
            // 提前标成 INVALID，否则取消竞态会永久吞掉新任务
            return false
        }
        // 只有当前 operation 已赢得稳定键仲裁时，才清理尚未开始的重复行
        validContenders
            .filter { (header, _) ->
                header.operationId != winner.first.operationId &&
                    header.state in REUSABLE_OPERATION_STATES
            }
            .forEach { (header, _) ->
                dao.transitionState(
                    operationId = header.operationId,
                    expectedStates = listOf(header.state),
                    state = "INVALID",
                    updatedAtMs = System.currentTimeMillis(),
                    errorCode = "DUPLICATE_STABLE_KEY_OPERATION"
                )
            }
        return true
    }

    suspend fun delete(context: Context, operationId: String) {
        val database = NeriUserDataDatabase.getInstance(context)
        database.withTransaction {
            database.downloadOperationDao().deleteHostAdmission(operationId)
            database.downloadOperationDao().delete(operationId)
        }
        networkPolicyCache.remove(operationId)
    }

    private val ARTIFACT_LEASE_RECOVERY_REBIND_STATES = setOf(
        "COMMITTING",
        "CORE_COMMITTED",
        "ASSETS_ENRICHING",
        "DEGRADED_COMPLETE",
        "RETRYABLE",
        "COMPLETED",
        "FINALIZED"
    )
}

internal suspend fun transitionStateInRoom(
    context: Context,
    operationId: String,
    expectedStates: List<String>,
    requestedState: String,
    errorCode: String?
): Boolean {
    if (expectedStates.isEmpty()) return false
    return NeriUserDataDatabase.getInstance(context).downloadOperationDao()
        .transitionState(
            operationId = operationId,
            expectedStates = expectedStates,
            state = requestedState,
            updatedAtMs = System.currentTimeMillis(),
            errorCode = errorCode
        ) > 0
}
