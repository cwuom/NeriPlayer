package moe.ouom.neriplayer.core.download.manager.batch.cancellation

import android.content.Context
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.generation.DownloadRequestGenerationTracker
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.policy.shouldScheduleCancellationConvergence

/** 取消入口固定旧 operation 身份的最长等待时间 */
internal const val DOWNLOAD_CANCEL_OPERATION_SNAPSHOT_TIMEOUT_MS = 2_000L

internal class DownloadCancellationRecovery(
    private val scope: CoroutineScope,
    private val downloadCancellation: DownloadCancellationState,
    private val requestGenerationTracker: DownloadRequestGenerationTracker,
    private val applicationContext: () -> Context,
    private val port: DownloadCancellationRecoveryPort
) {
    fun isCancellationCleanupStillCurrent(
        songKey: String,
        cancellationGeneration: Long?
    ): Boolean {
        // 新请求可以在旧传输退出前登记，但旧 operation 的 lease 仍必须
        // 收敛。operation 身份已经固定时，代次变化不能中断这条清理路径
        if (
            (downloadCancellation.operationIds(songKey)?.isNotEmpty() == true ||
                hasCancellationSnapshotBoundary(songKey)) &&
                (downloadCancellation.isCleanupActive(songKey) ||
                    downloadCancellation.isCancelled(songKey) ||
                    downloadCancellation.hasConvergence(songKey))
        ) {
            return true
        }
        return requestGenerationTracker.shouldKeepCancellationCleanup(
            songKey = songKey,
            cancellationGeneration = cancellationGeneration,
            cancelled = downloadCancellation.isCancelled(songKey)
        )
    }

    fun requestCancellationOperationSnapshot(
        context: Context,
        songKey: String,
        snapshotAtMs: Long = System.currentTimeMillis(),
        knownOperationId: String? = null
    ) {
        val normalizedKey = songKey.trim().takeIf(String::isNotBlank) ?: return
        val normalizedSnapshotAtMs = snapshotAtMs.coerceAtLeast(0L)
        val snapshotCutoff = downloadCancellation.putSnapshotCutoffIfAbsent(
            normalizedKey,
            normalizedSnapshotAtMs
        ) ?: normalizedSnapshotAtMs
        downloadCancellation.snapshotJob(normalizedKey)?.let { existing ->
            existing.start()
            return
        }
        val appContext = context.applicationContext
        val created = scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val persistedIds = try {
                DownloadExecutionRoomStore.findOperationIdsForSong(
                    context = appContext,
                    songKey = normalizedKey,
                    createdAtMsAtMost = snapshotCutoff
                )
            } catch (error: Throwable) {
                NPLogger.w(
                    TAG,
                    "取消入口读取 operation 身份失败，保留后续恢复凭据: " +
                        "songKey=$normalizedKey, error=${error.message}",
                    error
                )
                throw error
            }
            // 空结果只有在查询真正成功时才可作为已解析快照
            downloadCancellation.markSnapshotResolved(normalizedKey)
            val ids = buildSet {
                addAll(downloadCancellation.operationIds(normalizedKey).orEmpty())
                persistedIds.mapTo(this, String::trim)
                knownOperationId
                    ?.trim()
                    ?.takeIf(String::isNotBlank)
                    ?.let(::add)
            }
            if (ids.isNotEmpty()) {
                downloadCancellation.putOperationIds(normalizedKey, ids)
            }
            ids
        }
        val selected = downloadCancellation.putSnapshotJobIfAbsent(normalizedKey, created)
            ?: created
        if (selected === created) {
            created.invokeOnCompletion { failure ->
                downloadCancellation.removeSnapshotJob(normalizedKey, created)
                if (failure != null) {
                    downloadCancellation.clearSnapshotResolved(normalizedKey)
                }
            }
        } else {
            created.cancel()
        }
        selected.start()
    }

    suspend fun captureCancellationOperationIds(
        context: Context,
        songKey: String,
        fallbackOperationId: String? = null
    ): Set<String> {
        val normalizedKey = songKey.trim().takeIf(String::isNotBlank) ?: return emptySet()
        if (
            hasCancellationSnapshotBoundary(normalizedKey) &&
                !downloadCancellation.isSnapshotResolved(normalizedKey) &&
                downloadCancellation.snapshotJob(normalizedKey) == null
        ) {
            requestCancellationOperationSnapshot(
                context = context,
                songKey = normalizedKey
            )
        }
        val snapshotJob = downloadCancellation.snapshotJob(normalizedKey)
        val snapshotResult = snapshotJob?.let { job ->
            withTimeoutOrNull(DOWNLOAD_CANCEL_OPERATION_SNAPSHOT_TIMEOUT_MS.milliseconds) {
                try {
                    Result.success(job.await())
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Throwable) {
                    Result.failure(error)
                }
            }
        }
        val snapshotIds = snapshotResult?.getOrNull().orEmpty()
        if (snapshotResult?.isSuccess == true) {
            downloadCancellation.markSnapshotResolved(normalizedKey)
        } else if (snapshotResult != null) {
            downloadCancellation.clearSnapshotResolved(normalizedKey)
            NPLogger.w(
                TAG,
                "取消 operation 快照未完成，继续保留旧凭据: " +
                    "songKey=$normalizedKey"
            )
        }
        val existingIds = if (
            downloadCancellation.isCleanupActive(normalizedKey) ||
                downloadCancellation.isCancelled(normalizedKey) ||
                downloadCancellation.hasConvergence(normalizedKey)
        ) {
            downloadCancellation.operationIds(normalizedKey).orEmpty() + snapshotIds
        } else {
            snapshotIds
        }
        val persistedResult = withTimeoutOrNull(
            DOWNLOAD_CANCEL_OPERATION_SNAPSHOT_TIMEOUT_MS.milliseconds
        ) {
            try {
                Result.success(
                    DownloadExecutionRoomStore.findOperationIdsForSong(
                        context = context.applicationContext,
                        songKey = normalizedKey,
                        createdAtMsAtMost = downloadCancellation.snapshotCutoff(normalizedKey)
                    )
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                Result.failure(error)
            }
        }
        val persistedIds = persistedResult?.getOrNull().orEmpty()
        if (persistedResult?.isSuccess == true) {
            if (hasCancellationSnapshotBoundary(normalizedKey)) {
                downloadCancellation.markSnapshotResolved(normalizedKey)
            }
        } else if (persistedResult != null) {
            downloadCancellation.clearSnapshotResolved(normalizedKey)
            NPLogger.w(
                TAG,
                "读取取消 operation 身份失败，保留宿主凭据等待重试: " +
                    "songKey=$normalizedKey, error=${persistedResult.exceptionOrNull()?.message}"
            )
        } else if (hasCancellationSnapshotBoundary(normalizedKey)) {
            downloadCancellation.clearSnapshotResolved(normalizedKey)
            NPLogger.w(
                TAG,
                "读取取消 operation 身份超时，保留宿主凭据等待重试: " +
                    "songKey=$normalizedKey"
            )
        }
        val previousIds = downloadCancellation.operationIds(normalizedKey).orEmpty()
        val ids = buildSet {
            addAll(previousIds)
            addAll(existingIds)
            persistedIds.mapTo(this, String::trim)
            fallbackOperationId
                ?.trim()
                ?.takeIf(String::isNotBlank)
                ?.let(::add)
        }
        if (ids.isNotEmpty() || previousIds.isEmpty()) {
            downloadCancellation.putOperationIds(normalizedKey, ids)
        }
        return downloadCancellation.operationIds(normalizedKey).orEmpty()
    }

    fun clearCancellationTracking(
        songKey: String,
        operationIds: Set<String>? = null
    ) {
        val currentIds = downloadCancellation.operationIds(songKey)
        val matches = when {
            operationIds == null -> true
            operationIds.isEmpty() -> currentIds.isNullOrEmpty()
            else -> currentIds == operationIds
        }
        if (matches) {
            downloadCancellation.clearCleanupActive(songKey)
            downloadCancellation.removeOperationIds(songKey)
            downloadCancellation.removeSnapshotCutoff(songKey)
            downloadCancellation.clearSnapshotResolved(songKey)
            downloadCancellation.clearForceNew(songKey)
            downloadCancellation.removeSnapshotJob(songKey)?.cancel()
        }
    }

    suspend fun clearSongCancellationForFreshStart(
        context: Context,
        songKeys: Collection<String>
    ): Boolean {
        val keys = songKeys.filter(String::isNotBlank).toSet()
        if (keys.isEmpty()) {
            return true
        }
        val cancellationContextKeys = keys.filterTo(linkedSetOf()) { songKey ->
            downloadCancellation.isCleanupActive(songKey) ||
                downloadCancellation.isCancelled(songKey) ||
                downloadCancellation.hasConvergence(songKey) ||
                downloadCancellation.operationIds(songKey)?.isNotEmpty() == true ||
                hasCancellationSnapshotBoundary(songKey)
        }
        keys.forEach { songKey ->
            if (songKey in cancellationContextKeys) {
                requestCancellationOperationSnapshot(
                    context = context,
                    songKey = songKey
                )
            }
        }
        val snapshotReadiness = keys.associateWith { songKey ->
            awaitCancellationOperationSnapshot(songKey = songKey)
        }
        val snapshotsReady = snapshotReadiness.values.all { it }
        if (!snapshotsReady) {
            // 快照超时不能吞掉用户的新意图。已知旧身份继续排除；
            // 没有身份时由队列存储按 stable key 原子收集旧行并强制生成新 operation
            cancellationContextKeys
                .filter { songKey -> snapshotReadiness[songKey] != true }
                .forEach { songKey ->
                val operationIds = downloadCancellation.operationIdsOrEmpty(songKey)
                downloadCancellation.markCleanupActive(songKey)
                if (snapshotReadiness[songKey] != true ||
                    operationIds.isEmpty() ||
                    !hasCancellationSnapshotBoundary(songKey)
                ) {
                    downloadCancellation.markForceNew(songKey)
                }
                port.scheduleCancellationConvergence(
                    context = context,
                    songKey = songKey,
                    cancellationGeneration = null,
                    operationIds = operationIds
                )
            }
            NPLogger.w(
                TAG,
                "旧下载 operation 身份快照未完成，保留替代请求并交由收敛: " +
                    "songs=${keys.size}, timeoutMs=" +
                    DOWNLOAD_CANCEL_OPERATION_SNAPSHOT_TIMEOUT_MS
            )
        }
        val cancellationOperationIdsByKey = keys.associateWith { songKey ->
            if (songKey in cancellationContextKeys &&
                (snapshotReadiness[songKey] == true ||
                downloadCancellation.isSnapshotResolved(songKey)
                )
            ) {
                captureCancellationOperationIds(
                    context = context,
                    songKey = songKey
                )
            } else {
                downloadCancellation.operationIdsOrEmpty(songKey)
            }
        }
        val trackedCancellationKeys = cancellationOperationIdsByKey
            .filterValues { operationIds -> operationIds.isNotEmpty() }
            .keys
        persistFreshStartCancellation(
            context, keys.size, trackedCancellationKeys, cancellationOperationIdsByKey
        )
        // 先把进程退出留下的停止行恢复成可重试，再清除停止标记。
        // 如果顺序反过来，恢复查询看不到这些行，旧 RUNNING operation 会一直挡住泵
        val resumableKeys = keys - trackedCancellationKeys
        val prepared = runCatching {
            DownloadExecutionRoomStore.prepareExplicitResumesForStableKeys(
                context = context.applicationContext,
                stableKeys = resumableKeys
            )
            true
        }.onFailure { error ->
            NPLogger.w(TAG, "恢复用户停止的 operation 失败: ${error.message}", error)
        }.getOrDefault(false)
        val canUseForcedReplacement = keys.all { songKey ->
            cancellationOperationIdsByKey[songKey].orEmpty().isNotEmpty() ||
                downloadCancellation.requiresForceNew(songKey)
        }
        if (!prepared && !canUseForcedReplacement) return false
        val cleared = runCatching {
            DownloadExecutionRoomStore.clearUserStopForFreshStart(
                context = context.applicationContext,
                stableKeys = resumableKeys
            )
            true
        }.onFailure { error ->
            NPLogger.w(TAG, "清除下载停止标记失败: ${error.message}", error)
        }.getOrDefault(false)
        if (!cleared && !canUseForcedReplacement) {
            return false
        }
        // 取消 operation 的删除必须由收敛路径在文件清理确认后完成，
        // 这里不能提前删除仍可能被旧宿主使用的凭据
        downloadCancellation.unmarkCancelled(keys)
        return true
    }

    private suspend fun persistFreshStartCancellation(
        context: Context,
        songCount: Int,
        trackedCancellationKeys: Set<String>,
        cancellationOperationIdsByKey: Map<String, Set<String>>
    ) {
        // 已捕获的旧 operation 必须留在取消收敛的栅栏内，新的用户意图使用新身份
        // 如果释放旧 core 行，它会与替代 operation 争抢同一首歌并再次留下孤儿任务
        trackedCancellationKeys.forEach { songKey ->
            downloadCancellation.markForceNew(songKey)
        }
        // 先把旧行推进到取消态，避免新请求在取消收敛开始前被旧 RUNNING
        // operation 拒绝。身份集合已经按取消时间截断，不会触碰替代请求
        val cancellationPersisted = try {
            cancellationOperationIdsByKey.values
                .flatten()
                .distinct()
                .forEach { operationId ->
                    DownloadExecutionRoomStore.requestCancel(
                        context = context.applicationContext,
                        operationId = operationId
                    )
                }
            true
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "旧下载 operation 取消状态未能立即落盘，交由收敛重试: " +
                    "songs=$songCount, error=${error.message}",
                error
            )
            false
        }
        if (!cancellationPersisted) {
            NPLogger.d(TAG, "取消状态立即落盘失败，仍保留旧 operation 身份")
        }
        // 旧 operation 仍可能在传输线程中退出。先固定它的身份并保留收敛
        // job，新的请求只能使用新的 operation，不能取消或复用旧行
        cancellationOperationIdsByKey.forEach { (songKey, operationIds) ->
            if (shouldScheduleCancellationConvergence(
                    operationIds = operationIds,
                    snapshotBoundary = hasCancellationSnapshotBoundary(songKey)
                )
            ) {
                downloadCancellation.markCleanupActive(songKey)
                port.scheduleCancellationConvergence(
                    context = context,
                    songKey = songKey,
                    cancellationGeneration = null,
                    operationIds = operationIds
                )
            }
        }
    }

    suspend fun awaitCancellationOperationSnapshot(
        songKey: String
    ): Boolean {
        val normalizedKey = songKey.trim().takeIf(String::isNotBlank) ?: return true
        if (!hasCancellationSnapshotBoundary(normalizedKey)) return true
        val snapshotJob = downloadCancellation.snapshotJob(normalizedKey)
            ?: return downloadCancellation.isSnapshotResolved(normalizedKey)
        snapshotJob.start()
        val completed = withTimeoutOrNull(DOWNLOAD_CANCEL_OPERATION_SNAPSHOT_TIMEOUT_MS.milliseconds) {
            try {
                snapshotJob.await()
                true
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                false
            }
        } == true
        if (!completed || !downloadCancellation.isSnapshotResolved(normalizedKey)) {
            NPLogger.w(
                TAG,
                "取消 operation 身份快照超时，保留旧清理凭据: " +
                    "songKey=$normalizedKey, timeoutMs=" +
                DOWNLOAD_CANCEL_OPERATION_SNAPSHOT_TIMEOUT_MS
            )
        }
        return completed && downloadCancellation.isSnapshotResolved(normalizedKey)
    }

    fun requestOperationCancellation(songKeys: Collection<String>) {
        val keys = songKeys.filter(String::isNotBlank).toSet()
        if (keys.isEmpty()) {
            return
        }
        runCatching {
            val context = applicationContext()
            val operationStore = DownloadExecutionRoomStore.createOperationStore()
            keys.forEach { songKey ->
                val trackedOperationIds = downloadCancellation.operationIdsOrEmpty(songKey)
                val operationIds = if (trackedOperationIds.isNotEmpty()) {
                    trackedOperationIds
                } else if (!hasCancellationSnapshotBoundary(songKey)) {
                    operationStore.findOperationIdsForSong(context, songKey).also { ids ->
                        if (ids.isNotEmpty()) {
                            downloadCancellation.putOperationIds(songKey, ids.toSet())
                        }
                    }
                } else {
                    // 快照尚未完成时不能按 stableKey 查询，否则可能把刚创建
                    // 的替代 operation 标成旧任务并一并取消
                    emptySet()
                }
                operationIds
                    .forEach { operationId ->
                        operationStore.requestCancel(context, operationId)
                    }
            }
        }.onFailure { error ->
            NPLogger.w(TAG, "记录下载 operation 取消状态失败: count=${keys.size}, ${error.message}", error)
        }
    }

    fun hasCancellationSnapshotBoundary(songKey: String): Boolean {
        return downloadCancellation.hasSnapshotCutoff(songKey) ||
            downloadCancellation.hasSnapshotJob(songKey)
    }
}

internal interface DownloadCancellationRecoveryPort {
    fun scheduleCancellationConvergence(
        context: Context,
        songKey: String,
        cancellationGeneration: Long?,
        operationIds: Set<String>
    )
}
