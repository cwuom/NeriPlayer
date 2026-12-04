package moe.ouom.neriplayer.core.player.download.runtime

import android.content.Context
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.state.isPostCoreDownloadOperationState
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.player.download.AUDIO_DOWNLOAD_TAG
import moe.ouom.neriplayer.core.player.download.playback.shouldAbortDownloadWork
import moe.ouom.neriplayer.core.player.download.playback.shouldPreserveWorkingArtifactsAfterCancellation
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressStore
import moe.ouom.neriplayer.core.player.download.transfer.AudioHlsResumeStore
import moe.ouom.neriplayer.platform.youtube.api.transport.isTrustedYouTubeHost
import okhttp3.OkHttpClient
import okhttp3.Request
import moe.ouom.neriplayer.core.download.StartupRecoveryResult
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.deleteWorkingDownloadArtifacts

internal fun isDownloadClearFenceBlockingWork(
    songKey: String,
    operationId: String?
): Boolean {
    return PersistentDownloadClearFenceStore.isBlocked(
        context = DownloadHosts.environment.applicationContext,
        stableKey = songKey,
        operationId = operationId
    )
}

internal fun isCancellationCleanupOwnedByClearFence(
    songKey: String,
    operationId: String,
    preserveCancellationArtifacts: Boolean
): Boolean {
    return !preserveCancellationArtifacts &&
        isDownloadClearFenceBlockingWork(
            songKey = songKey,
            operationId = operationId
        )
}

internal suspend fun cleanupCancelledPendingArtifactsWithLease(
    context: Context,
    songKey: String,
    operationId: String
): StartupRecoveryResult = withContext(NonCancellable) {
    val appContext = context.applicationContext
    val deleteLease = try {
        ManagedDownloadDirectoryMutationFence.acquireDeleteLeaseOrNull(appContext)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        NPLogger.w(
            AUDIO_DOWNLOAD_TAG,
            "取消下载 pending 清理获取目录租约失败，保留恢复凭据: " +
                "songKey=$songKey, operationId=$operationId, " +
                "${error.javaClass.simpleName}: ${error.message}",
            error
        )
        return@withContext StartupRecoveryResult(
            failedCount = 1
        )
    } ?: run {
        // 目录迁移期间拿不到删除租约是正常的并发结果，凭据会由恢复任务继续处理
        NPLogger.d(
            AUDIO_DOWNLOAD_TAG,
            "目录迁移或其他目录变更进行中，延后取消下载 pending 清理: " +
                "songKey=$songKey, operationId=$operationId"
        )
        return@withContext StartupRecoveryResult(
            failedCount = 1
        )
    }

    try {
        ManagedDownloadStorage.cleanupCancelledPendingDownloadArtifacts(
            context = appContext,
            stableKey = songKey,
            operationId = operationId
        )
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        NPLogger.w(
            AUDIO_DOWNLOAD_TAG,
            "取消下载 pending 半成品清理失败，保留恢复凭据: " +
                "songKey=$songKey, operationId=$operationId, " +
                "${error.javaClass.simpleName}: ${error.message}",
            error
        )
        StartupRecoveryResult(failedCount = 1)
    } finally {
        deleteLease.close()
    }
}

internal fun cancelYouTubeCalls(calls: Iterable<okhttp3.Call>): Int {
    val youtubeCalls = calls.filter { call ->
        isTrustedYouTubeHost(call.request().url.host)
    }
    youtubeCalls.forEach(okhttp3.Call::cancel)
    return youtubeCalls.size
}

internal class AudioDownloadCancellation(
    private val operationRegistry: AudioDownloadOperationRegistry,
    private val progressStore: AudioDownloadProgressStore,
    private val hlsResumeStore: AudioHlsResumeStore
) {
    private val cancelled = MutableStateFlow(false)

    fun isAllDownloadsCancelled(): Boolean = cancelled.value

    internal fun markCoreCommittedOperation(operationId: String) {
        operationRegistry.markCoreCommitted(operationId)
        operationRegistry.clearExecutionHostPaused(operationId)
    }

    internal fun cancelSongDownload(songKey: String) {
        val calls = operationRegistry.withMutationLock {
            operationRegistry.removeNetworkPolicyPaused(songKey)
            val operationIds = operationRegistry.activeOperationIdsForSong(songKey)
            operationIds.forEach(operationRegistry::clearCoreCommitted)
            operationRegistry.markExecutionHostPaused(operationIds)
            operationRegistry.revokeReference(songKey, operationIds)
            operationRegistry.clearInactiveExecutionHostPausesExcept(operationIds)
            operationRegistry.snapshotActiveCalls(songKey)
        }
        calls.forEach { call ->
            call.cancel()
        }
        progressStore.clearPublished(songKey)
        progressStore.clearVisibleProgressForSong(songKey)
    }

    internal fun cancelDownload() {
        val calls = operationRegistry.withMutationLock {
            operationRegistry.clearNetworkPolicyPaused()
            val operationIds = operationRegistry.activeOperationIds()
            operationIds.forEach(operationRegistry::clearCoreCommitted)
            operationRegistry.markExecutionHostPaused(operationIds)
            operationRegistry.revokeAllReferences()
            operationRegistry.snapshotActiveCalls()
        }
        cancelled.value = true
        progressStore.invalidateBatchSession()
        calls.forEach { call ->
            call.cancel()
        }
        progressStore.clearVisibleProgress()
        progressStore.clearBatchProgress()
        progressStore.clearAllPublished()
    }

    internal fun pauseDownloadsForNetworkPolicy(songKeys: Collection<String>) {
        val normalizedKeys = songKeys
            .mapNotNull { it.takeIf(String::isNotBlank) }
            .distinct()
        if (normalizedKeys.isEmpty()) {
            return
        }
        val calls = operationRegistry.withMutationLock {
            operationRegistry.addNetworkPolicyPaused(normalizedKeys)
            normalizedKeys.forEach { songKey ->
                val operationIds = operationRegistry.activeOperationIdsForSong(songKey)
                operationRegistry.markExecutionHostPaused(operationIds)
                operationRegistry.revokeReference(songKey, operationIds)
            }
            normalizedKeys.flatMap(operationRegistry::snapshotActiveCalls).distinct()
        }
        calls.forEach { call -> call.cancel() }
        progressStore.currentProgress()?.songKey
            ?.takeIf(normalizedKeys::contains)
            ?.let(progressStore::clearVisibleProgressForSong)
        normalizedKeys.forEach(progressStore::clearPublished)
    }

    internal fun pauseSongDownloadForExecutionHost(songKey: String) {
        val normalizedKey = songKey.takeIf(String::isNotBlank) ?: return
        val calls = operationRegistry.withMutationLock {
            operationRegistry.addNetworkPolicyPaused(setOf(normalizedKey))
            val operationIds = operationRegistry.activeOperationIdsForSong(normalizedKey)
            operationRegistry.markExecutionHostPaused(operationIds)
            operationRegistry.revokeReference(normalizedKey, operationIds)
            operationRegistry.snapshotActiveCalls(normalizedKey)
        }
        calls.forEach { call ->
            call.cancel()
        }
        progressStore.clearPublished(normalizedKey)
        progressStore.clearVisibleProgressForSong(normalizedKey)
    }

    internal fun cancelOperationDownload(
        songKey: String,
        operationIds: Collection<String>
    ): Int {
        val normalizedIds = operationIds
            .map(String::trim)
            .filter(String::isNotBlank)
            .toSet()
        if (normalizedIds.isEmpty()) return 0
        val calls = operationRegistry.withMutationLock {
            // 先封存 operation，再取消当前调用，防止旧协程在取消窗口内新建请求
            normalizedIds.forEach(operationRegistry::clearCoreCommitted)
            operationRegistry.markExecutionHostPaused(normalizedIds)
            operationRegistry.revokeReference(songKey, normalizedIds)
            operationRegistry.snapshotActiveCalls(normalizedIds)
        }
        calls.forEach(okhttp3.Call::cancel)
        normalizedIds.forEach { operationId ->
            progressStore.clearPublished(
                songKey = songKey,
                expectedOperationId = operationId
            )
        }
        val visibleOperationId = progressStore.currentProgress()
            ?.takeIf { progress -> progress.songKey == songKey }
            ?.operationId
        if (visibleOperationId in normalizedIds) {
            progressStore.clearVisibleProgressForSong(
                songKey = songKey,
                expectedOperationId = visibleOperationId
            )
        }
        normalizedIds.forEach { operationId ->
            operationRegistry.clearExecutionHostPausedIfInactive(setOf(operationId))
        }
        return calls.size
    }

    internal fun pauseOperationDownloadForExecutionHost(
        operationId: String,
        durableState: String? = null
    ): Boolean {
        val normalizedId = operationId.trim().takeIf(String::isNotBlank) ?: return false
        if (isPostCoreDownloadOperationState(durableState)) {
            operationRegistry.clearExecutionHostPaused(normalizedId)
            NPLogger.d(
                AUDIO_DOWNLOAD_TAG,
                "宿主停止跳过已提交 core operation: operationId=$normalizedId, " +
                    "state=$durableState"
            )
            return false
        }
        var skippedCoreCommitted = false
        var songKey: String? = null
        val calls = operationRegistry.withMutationLock {
            if (operationRegistry.isCoreCommitted(normalizedId)) {
                operationRegistry.clearExecutionHostPaused(normalizedId)
                skippedCoreCommitted = true
                emptyList()
            } else {
                songKey = operationRegistry.songKeyForOperation(normalizedId)
                val currentSongKey = songKey
                if (currentSongKey == null) {
                    emptyList()
                } else {
                    operationRegistry.markExecutionHostPaused(normalizedId)
                    operationRegistry.revokeReference(currentSongKey, setOf(normalizedId))
                    operationRegistry.snapshotActiveCalls(listOf(normalizedId))
                }
            }
        }
        if (skippedCoreCommitted) {
            NPLogger.d(
                AUDIO_DOWNLOAD_TAG,
                "宿主停止跳过已提交 core operation: operationId=$normalizedId"
            )
            return false
        }
        val resolvedSongKey = songKey ?: return false
        calls.forEach(okhttp3.Call::cancel)
        progressStore.clearPublished(
            songKey = resolvedSongKey,
            expectedOperationId = normalizedId
        )
        val visibleProgress = progressStore.currentProgress()
        if (
            visibleProgress?.songKey == resolvedSongKey &&
                visibleProgress.operationId == normalizedId
        ) {
            progressStore.clearVisibleProgressForSong(
                songKey = resolvedSongKey,
                expectedOperationId = normalizedId
            )
        }
        return true
    }

    internal fun ensureSongDownloadNotCancelled(
        songKey: String,
        stage: String,
        batchSessionId: Long? = null,
        attemptId: Long? = null,
        operationId: String? = null,
        requireActiveAttempt: Boolean = true
    ) {
        val attemptAllowsWork = if (requireActiveAttempt) {
            GlobalDownloadManager.isDownloadAttemptActive(songKey, attemptId)
        } else {
            attemptId == null || GlobalDownloadManager.isDownloadAttemptCurrent(songKey, attemptId)
        }
        val normalizedOperationId = operationId
            ?.trim()
            ?.takeIf(String::isNotBlank)
        val clearFenceAllowsWork = !isDownloadClearFenceBlockingWork(
            songKey = songKey,
            operationId = normalizedOperationId
        )
        val operationAllowsWork = normalizedOperationId?.let { id ->
            operationRegistry.allowsReference(songKey, id) &&
                !operationRegistry.isExecutionHostPaused(id) &&
                clearFenceAllowsWork
        } ?: clearFenceAllowsWork
        if (!shouldAbortDownloadWork(
                // 后台补齐复用已提交音频，不应继承上一轮全局取消标志
                allDownloadsCancelled = cancelled.value && requireActiveAttempt,
                batchSessionCurrent = progressStore.isBatchSessionCurrent(batchSessionId),
                songCancelled = GlobalDownloadManager.isSongCancelled(songKey),
                networkPolicyPaused = operationRegistry.isNetworkPolicyPaused(songKey),
                attemptAllowsWork = attemptAllowsWork,
                operationAllowsWork = operationAllowsWork
            )
        ) {
            return
        }
        NPLogger.d(AUDIO_DOWNLOAD_TAG, "检测到下载取消: songKey=$songKey, stage=$stage")
        progressStore.clearVisibleProgressForSong(
            songKey = songKey,
            expectedAttemptId = attemptId,
            expectedOperationId = operationId
        )
        throw java.util.concurrent.CancellationException("Download cancelled during $stage")
    }

    internal fun <T> withNetworkPolicyMutationPermit(
        songKey: String,
        stage: String,
        batchSessionId: Long? = null,
        attemptId: Long? = null,
        operationId: String? = null,
        requireActiveAttempt: Boolean = true,
        block: () -> T
    ): T {
        return operationRegistry.withMutationLock {
            ensureSongDownloadNotCancelled(
                songKey = songKey,
                stage = stage,
                batchSessionId = batchSessionId,
                attemptId = attemptId,
                operationId = operationId,
                requireActiveAttempt = requireActiveAttempt
            )
            block()
        }
    }

    internal fun ensureDownloadNotCancelled(
        songId: Long,
        songKey: String,
        destFile: File,
        batchSessionId: Long? = null,
        attemptId: Long? = null,
        operationId: String? = null
    ) {
        val shouldAbort = operationRegistry.withMutationLock {
            val normalizedOperationId = operationId
                ?.trim()
                ?.takeIf(String::isNotBlank)
            val clearFenceAllowsWork = !isDownloadClearFenceBlockingWork(
                songKey = songKey,
                operationId = normalizedOperationId
            )
            val operationAllowsWork = normalizedOperationId?.let { id ->
                operationRegistry.allowsReference(songKey, id) &&
                    !operationRegistry.isExecutionHostPaused(id) &&
                    clearFenceAllowsWork
            } ?: clearFenceAllowsWork
            shouldAbortDownloadWork(
                allDownloadsCancelled = cancelled.value,
                batchSessionCurrent = progressStore.isBatchSessionCurrent(batchSessionId),
                songCancelled = GlobalDownloadManager.isSongCancelled(songKey),
                networkPolicyPaused = operationRegistry.isNetworkPolicyPaused(songKey),
                attemptAllowsWork = GlobalDownloadManager.isDownloadAttemptActive(songKey, attemptId),
                operationAllowsWork = operationAllowsWork
            )
        }
        if (shouldAbort) {
            NPLogger.d(AUDIO_DOWNLOAD_TAG, "下载被取消，停止分块下载: songId=$songId")
            val preserveCancellationArtifacts =
                shouldPreserveWorkingArtifactsAfterCancellation(
                    cancellation = true,
                    allDownloadsCancelled = cancelled.value,
                    songCancelled = GlobalDownloadManager.isSongCancelled(songKey),
                    networkPolicyPaused = operationRegistry.isNetworkPolicyPaused(songKey)
                )
            if (!preserveCancellationArtifacts) {
                deleteWorkingFileUnlessNetworkPolicyPaused(songKey, destFile)
            }
            progressStore.clearVisibleProgressForSong(
                songKey = songKey,
                expectedAttemptId = attemptId,
                expectedOperationId = operationId
            )
            throw java.util.concurrent.CancellationException("Download cancelled")
        }
    }

    internal fun deleteWorkingFile(tempFile: File?) {
        hlsResumeStore.clear(tempFile)
        deleteWorkingDownloadArtifacts(tempFile)
    }

    internal fun deleteWorkingFileUnlessNetworkPolicyPaused(
        songKey: String,
        tempFile: File?
    ): Boolean {
        return operationRegistry.withMutationLock {
            if (operationRegistry.isNetworkPolicyPaused(songKey)) {
                false
            } else {
                deleteWorkingFile(tempFile)
                true
            }
        }
    }

    internal inline fun <T> executeTrackedCall(
        client: okhttp3.OkHttpClient,
        request: Request,
        songKey: String,
        operationId: String? = null,
        requireActiveAttempt: Boolean = true,
        block: (okhttp3.Response) -> T
    ): T {
        val call = client.newCall(request)
        val normalizedOperationId = operationId
            ?.trim()
            ?.takeIf(String::isNotBlank)
        val pausedBeforeExecution = operationRegistry.withMutationLock {
            operationRegistry.registerActiveCall(songKey, call, normalizedOperationId)
            operationRegistry.isNetworkPolicyPaused(songKey) ||
                normalizedOperationId?.let(operationRegistry::isExecutionHostPaused) == true
        }
        try {
            if (pausedBeforeExecution) {
                call.cancel()
                throw java.util.concurrent.CancellationException(
                    if (
                        normalizedOperationId?.let(
                            operationRegistry::isExecutionHostPaused
                        ) == true
                    ) {
                        "Download execution host paused"
                    } else {
                        "Download paused for network policy"
                    }
                )
            }
            return call.execute().use(block)
        } catch (error: IOException) {
            if (
                call.isCanceled() ||
                (cancelled.value && requireActiveAttempt) ||
                operationRegistry.isNetworkPolicyPaused(songKey) ||
                GlobalDownloadManager.isSongCancelled(songKey)
            ) {
                progressStore.clearVisibleProgressForSong(
                    songKey = songKey,
                    expectedOperationId = normalizedOperationId
                )
                throw java.util.concurrent.CancellationException("Download cancelled").apply {
                    initCause(error)
                }
            }
            throw error
        } finally {
            operationRegistry.withMutationLock {
                operationRegistry.unregisterActiveCall(songKey, call, normalizedOperationId)
            }
        }
    }

    internal fun isOperationPausedForExecutionHost(operationId: String): Boolean {
        val normalizedId = operationId.trim()
        return normalizedId.isNotBlank() &&
            operationRegistry.isExecutionHostPaused(normalizedId)
    }

    internal fun clearOperationPauseForExecutionHost(operationId: String) {
        val normalizedId = operationId.trim()
        if (normalizedId.isNotBlank()) {
            operationRegistry.clearExecutionHostPaused(normalizedId)
        }
    }

    fun cancelActiveYouTubeDownloads() {
        cancelYouTubeCalls(operationRegistry.snapshotActiveCalls())
    }

    /** 重置取消标志 */
    fun resetCancelFlag() {
        cancelled.value = false
    }
}

internal fun resolveWorkingFileBytes(tempFile: File?): Long {
    return tempFile?.takeIf(File::exists)?.length()?.coerceAtLeast(0L) ?: 0L
}

internal fun storageSpaceOwnerKey(
    operationId: String?,
    attemptId: Long?,
    songKey: String,
    file: File
): String {
    return buildString {
        append("download-output:")
        append(operationId?.trim().orEmpty().ifBlank { "anonymous" })
        append('#')
        append(attemptId ?: 0L)
        append(':')
        append(songKey)
        append(':')
        append(file.absolutePath)
    }
}
