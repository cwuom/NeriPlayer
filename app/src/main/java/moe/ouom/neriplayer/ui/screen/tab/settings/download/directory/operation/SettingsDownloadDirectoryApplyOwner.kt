package moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.operation

import android.content.Context
import android.content.res.Resources
import androidx.compose.runtime.MutableState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.execution.clear.endDownloadDirectoryChange
import moe.ouom.neriplayer.core.download.execution.clear.switchDownloadDirectory
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingBusyException
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingPhase
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshOutcome
import kotlin.time.Duration.Companion.milliseconds

private const val DOWNLOAD_DIRECTORY_REFRESH_TIMEOUT_MS = 30_000L

internal interface DownloadDirectoryApplyGateway {
    suspend fun tryBeginExclusive(): String?
    fun currentBusyReason(): ManagedLibraryProcessingReason?
    /** 旧目录上还有收尾没做完时返回 false，目录保持不变 */
    suspend fun configure(uri: String?, label: String?): Boolean
    fun refresh(
        operationId: String,
        onResult: suspend (ManagedLibraryRefreshOutcome) -> Unit
    ): Deferred<Unit>
    suspend fun complete(operationId: String)
    suspend fun waitingForRetry(operationId: String)
    fun releasePreviousPermission(uri: String?)
}

internal class AndroidDownloadDirectoryApplyGateway(context: Context) : DownloadDirectoryApplyGateway {
    private val context = context.applicationContext

    override suspend fun tryBeginExclusive(): String? =
        ManagedLibraryProcessingCoordinator.tryBeginExclusive(
            context = context,
            reason = ManagedLibraryProcessingReason.DIRECTORY_CHANGE,
            phase = ManagedLibraryProcessingPhase.REBUILDING_INDEX
        )

    override fun currentBusyReason(): ManagedLibraryProcessingReason? =
        ManagedLibraryProcessingCoordinator.state.value.reason

    override suspend fun configure(uri: String?, label: String?): Boolean = switchDownloadDirectory(uri, label)

    override fun refresh(
        operationId: String,
        onResult: suspend (ManagedLibraryRefreshOutcome) -> Unit
    ): Deferred<Unit> =
        GlobalDownloadManager.refreshDownloadDirectory(
            context = context,
            operationId = operationId
        ) { outcome ->
            withContext(Dispatchers.Main.immediate) { onResult(outcome) }
        }

    override suspend fun complete(operationId: String) {
        endDownloadDirectoryChange(context, operationId)
    }

    override suspend fun waitingForRetry(operationId: String) {
        ManagedLibraryProcessingCoordinator.waitingForRetry(context, operationId)
    }

    override fun releasePreviousPermission(uri: String?) {
        ManagedDownloadStorage.releasePersistedDirectoryPermission(context, uri)
    }
}

internal fun appliedDownloadDirectoryMessageId(targetUri: String?): Int =
    if (targetUri.isNullOrBlank()) CoreCommonR.string.settings_download_directory_reset_done
    else CoreCommonR.string.settings_download_directory_selected

internal class DownloadDirectoryApplyOwner(
    private val gateway: DownloadDirectoryApplyGateway,
    private val resources: Resources,
    private val saveDirectory: suspend (String?, String?) -> Unit,
    private val onInlineMessageChange: (String?) -> Unit,
    private val isPreparingState: MutableState<Boolean>,
    private val permissionLostState: MutableState<Boolean>
) {
    suspend fun apply(
        targetUri: String?,
        targetSummary: String,
        previousUri: String?,
        shouldReleasePreviousPermission: Boolean
    ) {
        isPreparingState.value = false
        val operationId = gateway.tryBeginExclusive()
            ?: throw ManagedLibraryProcessingBusyException(gateway.currentBusyReason())
        val session = DownloadDirectoryApplySession(
            gateway, resources, onInlineMessageChange, operationId,
            targetUri, previousUri, shouldReleasePreviousPermission
        )
        val targetLabel = targetSummary.takeIf { !targetUri.isNullOrBlank() }
        configureOrRelease(operationId, targetUri, targetLabel)
        try {
            saveOrGoBack(operationId, targetUri, targetLabel, previousUri)
            NPLogger.i("DownloadDirectory", "Download directory applied: operation=$operationId, custom=${targetLabel != null}")
            permissionLostState.value = false
            session.refresh()
        } catch (error: CancellationException) {
            withContext(NonCancellable) { runCatching { session.markWaiting(showMessage = false) } }
            throw error
        } catch (error: Exception) {
            runCatching { session.markWaiting(showMessage = false) }
            throw error
        }
    }

    /** 目录没换成就把“正在换目录”的记录收掉，否则下载会一直被拦住 */
    private suspend fun configureOrRelease(operationId: String, targetUri: String?, targetLabel: String?) {
        var configured = false
        try {
            configured = gateway.configure(targetUri, targetLabel)
        } finally {
            if (!configured) withContext(NonCancellable) { gateway.complete(operationId) }
        }
        if (!configured) throw ManagedLibraryProcessingBusyException(ManagedLibraryProcessingReason.DIRECTORY_CHANGE)
    }

    /** 新目录没存下来就用回旧目录，否则重启后会找不到这期间下载的歌。存到一半离开设置页也要存完 */
    private suspend fun saveOrGoBack(
        operationId: String,
        targetUri: String?,
        targetLabel: String?,
        previousUri: String?
    ) = withContext(NonCancellable) {
        try {
            saveDirectory(targetUri, targetLabel)
        } catch (error: Exception) {
            NPLogger.w("DownloadDirectory", "Save download directory failed, back to the previous one: operation=$operationId", error)
            gateway.configure(previousUri, null)
            runCatching { gateway.complete(operationId) }.exceptionOrNull()?.let(error::addSuppressed)
            throw error
        }
    }
}

private class DownloadDirectoryApplySession(
    private val gateway: DownloadDirectoryApplyGateway,
    private val resources: Resources,
    private val onInlineMessageChange: (String?) -> Unit,
    private val operationId: String,
    private val targetUri: String?,
    private val previousUri: String?,
    private val shouldReleasePreviousPermission: Boolean
) {
    private val mutex = Mutex()
    private var finished = false

    suspend fun refresh() {
        // 扫描和完整收尾都由同一个后台任务持有，设置页只限制自己的等待时间
        val refresh = gateway.refresh(operationId, ::finish)
        if (withTimeoutOrNull(DOWNLOAD_DIRECTORY_REFRESH_TIMEOUT_MS.milliseconds) { refresh.await() } == null) {
            markWaiting(showMessage = true)
        }
    }

    private suspend fun finish(outcome: ManagedLibraryRefreshOutcome) = mutex.withLock {
        NPLogger.i("DownloadDirectory", "Download directory refreshed: operation=$operationId, songs=${(outcome as? ManagedLibraryRefreshOutcome.Published)?.songCount}, " +
            "preserved=${(outcome as? ManagedLibraryRefreshOutcome.Preserved)?.reason}")
        try {
            if (outcome is ManagedLibraryRefreshOutcome.Published) {
                if (shouldReleasePreviousPermission) gateway.releasePreviousPermission(previousUri)
                onInlineMessageChange(resources.getString(appliedDownloadDirectoryMessageId(targetUri)))
                gateway.complete(operationId)
            } else {
                gateway.waitingForRetry(operationId)
                showRetryMessage()
            }
            finished = true
        } catch (error: Exception) {
            NPLogger.w("DownloadDirectory", "Finish download directory switch failed: operation=$operationId", error)
            showRetryMessage()
            throw error
        }
    }

    suspend fun markWaiting(showMessage: Boolean) {
        // 收尾已经持有锁时由它负责结果，前台不能在超时后继续等待这把锁
        if (!mutex.tryLock()) return
        try {
            if (!finished) {
                gateway.waitingForRetry(operationId)
                if (showMessage) showRetryMessage()
            }
        } finally {
            mutex.unlock()
        }
    }

    private fun showRetryMessage() {
        onInlineMessageChange(resources.getString(CoreCommonR.string.managed_library_processing_retry))
    }
}
