package moe.ouom.neriplayer.core.player.download.runtime
import android.content.Context
import java.io.File
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.host.DownloadTransferAdmissionDeferredException
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTrace
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTracePhase
import moe.ouom.neriplayer.core.download.observability.DownloadOperationTraceToken
import moe.ouom.neriplayer.core.download.observability.DownloadStartupTrace
import moe.ouom.neriplayer.core.download.resource.permit.DownloadTransferPermitRegistry
import moe.ouom.neriplayer.core.player.download.DownloadTransportKind
import moe.ouom.neriplayer.core.player.download.DownloadedPayloadSummary
import moe.ouom.neriplayer.core.player.download.ResolvedDownloadSource
import moe.ouom.neriplayer.core.player.download.network.AudioDownloadHttpClient
import moe.ouom.neriplayer.core.player.download.network.DownloadParallelismController
import moe.ouom.neriplayer.core.player.download.transfer.AudioDownloadFileTransfer
import moe.ouom.neriplayer.core.player.download.transfer.AudioDownloadHlsTransfer
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import okhttp3.Request

internal class AudioDownloadTransferCycle(
    private val transferPermitRegistry: DownloadTransferPermitRegistry,
    private val downloadParallelism: Lazy<DownloadParallelismController>
) {
    /**
     * 一次 transfer cycle 持有网络槽位直到最小 Core Commit 完成
     *
     * 网络 I/O 结束时只关闭 active 标记，permit 本身由调用方的 Core Commit 继续持有
     */
    internal suspend fun <T> withTransferCyclePermit(
        context: Context,
        ownerKey: String,
        traceToken: DownloadOperationTraceToken?,
        operationId: String? = null,
        attemptId: Long? = null,
        block: suspend (
            permit: DownloadTransferPermitRegistry.Permit,
            markNetworkFinished: () -> Unit,
            transferOwnerToken: Long?
        ) -> T
    ): T {
        val configured = downloadParallelism.value.snapshot(context)
        transferPermitRegistry.updateConfiguredParallelism(
            requestedParallelism = configured.value,
            reason = "user_setting",
            configurationRevision = configured.revision
        )
        val allowSingleOverflow = operationId?.let { normalizedOperationId ->
            GlobalDownloadManager.consumeManualRetryTransferBoost(normalizedOperationId)
        } == true
        val permit = transferPermitRegistry.acquire(
            ownerKey = ownerKey,
            allowSingleOverflow = allowSingleOverflow
        )
        var networkFinished = false
        fun markNetworkFinished() {
            if (networkFinished) return
            permit.markNetworkIoFinished()
            DownloadOperationTrace.mark(
                traceToken,
                DownloadOperationTracePhase.NETWORK_FINISHED
            )
            networkFinished = true
        }
        try {
            DownloadOperationTrace.mark(
                traceToken,
                DownloadOperationTracePhase.NETWORK_PERMIT_GRANTED
            )
            val transferOwnerToken = operationId?.let { normalizedOperationId ->
                DownloadExecutionHosts.onTransferStarted(
                    context = context.applicationContext,
                    operationId = normalizedOperationId,
                    attemptId = attemptId,
                    transferPermitOwnerKey = permit.ownerKey
                )
            }
            if (operationId != null && transferOwnerToken == null) {
                throw DownloadTransferAdmissionDeferredException(
                    operationId = operationId,
                    attemptId = attemptId
                )
            }
            permit.markNetworkIoStarted()
            DownloadOperationTrace.mark(
                traceToken,
                DownloadOperationTracePhase.NETWORK_STARTED
            )
            DownloadStartupTrace.markTransferStarted()
            return block(permit, ::markNetworkFinished, transferOwnerToken)
        } finally {
            withContext(NonCancellable) {
                markNetworkFinished()
                permit.release()
                DownloadOperationTrace.mark(
                    traceToken,
                    DownloadOperationTracePhase.NETWORK_PERMIT_RELEASED
                )
            }
        }
    }

    /** 网络仍在读取但暂时没有形成进度事件时，单独刷新传输看门狗心跳 */
    internal fun markTransferNetworkActivity(
        operationId: String?,
        attemptId: Long?,
        songKey: String,
        transferGeneration: Long?
    ) {
        transferGeneration ?: return
        transferPermitRegistry.markNetworkActivity(
            ownerKey = DownloadTransferPermitRegistry.ownerKey(
                operationId = operationId,
                attemptId = attemptId,
                stableKey = songKey
            ),
            generation = transferGeneration
        )
    }
}

internal class AudioDownloadPayloadTransfer(
    private val httpClient: AudioDownloadHttpClient,
    private val fileTransfer: AudioDownloadFileTransfer,
    private val hlsTransfer: AudioDownloadHlsTransfer
) {
    internal suspend fun downloadPayloadForTransport(
        transportKind: DownloadTransportKind,
        resolved: ResolvedDownloadSource,
        request: Request,
        workingFile: File,
        fileName: String,
        workingSong: SongItem,
        batchSessionId: Long?,
        attemptId: Long?,
        effectiveOperationId: String,
        transferGeneration: Long
    ): DownloadedPayloadSummary {
        val client = httpClient.client
        return when (transportKind) {
            DownloadTransportKind.HLS -> hlsTransfer.download(
                client = client,
                playlistRequest = request,
                destFile = workingFile,
                displayFileName = fileName,
                songId = workingSong.id,
                songKey = workingSong.stableKey(),
                totalBytesHint = resolved.contentLength ?: 0L,
                batchSessionId = batchSessionId,
                attemptId = attemptId,
                operationId = effectiveOperationId,
                transferGeneration = transferGeneration
            )
            DownloadTransportKind.DIRECT,
            DownloadTransportKind.CHUNKED_RANGE -> fileTransfer.download(
                client = client,
                request = request,
                destFile = workingFile,
                displayFileName = fileName,
                songId = workingSong.id,
                songKey = workingSong.stableKey(),
                batchSessionId = batchSessionId,
                attemptId = attemptId,
                operationId = effectiveOperationId,
                transferGeneration = transferGeneration
            )
        }
    }
}
