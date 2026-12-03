package moe.ouom.neriplayer.core.player.download.network

import android.content.Context
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.core.player.download.transfer.AudioDownloadTransferPolicy
import moe.ouom.neriplayer.data.traffic.hasConfirmedInternetAccess

internal const val TRANSIENT_DOWNLOAD_OFFLINE_RECOVERY_WAIT_MS = 12_000L

internal const val TRANSIENT_DOWNLOAD_NETWORK_SETTLE_MS = 750L

internal const val DOWNLOAD_RETRY_POLL_SLICE_MS = 250L

internal class DownloadRetrySignal(
    private val cancellation: AudioDownloadCancellation
) {
    private val wakeSignal = MutableStateFlow(0L)

    val version: StateFlow<Long> = wakeSignal.asStateFlow()

    fun advance() {
        wakeSignal.value = AudioDownloadTransferPolicy.advanceRetryWakeSignalVersion(wakeSignal.value)
    }

    internal suspend fun waitForRetryOrCancellation(
        context: Context,
        songKey: String,
        delayMs: Long,
        batchSessionId: Long? = null,
        attemptId: Long? = null,
        operationId: String? = null
    ) {
        val initialDelayMs = delayMs.coerceAtLeast(0L)
        // 下载重试只接受已确认的 INTERNET_CAPABILITY_INTERNET，未知状态不能
        // 被当作在线或蜂窝网络，避免切网窗口误恢复或误暂停
        val startedOffline = !context.hasConfirmedInternetAccess()
        var remainingMs = if (startedOffline) {
            maxOf(initialDelayMs, TRANSIENT_DOWNLOAD_OFFLINE_RECOVERY_WAIT_MS)
        } else {
            initialDelayMs
        }
        var recoveredOnlineAtMs: Long? = null
        var observedWakeSignalVersion = version.value
        while (remainingMs > 0L) {
            cancellation.ensureSongDownloadNotCancelled(
                songKey = songKey,
                stage = "retry_wait",
                batchSessionId = batchSessionId,
                attemptId = attemptId,
                operationId = operationId
            )
            val hasConfirmedInternetNow = context.hasConfirmedInternetAccess()
            if (startedOffline && hasConfirmedInternetNow) {
                val nowMs = System.currentTimeMillis()
                val recoveredAtMs = recoveredOnlineAtMs ?: nowMs.also { recoveredOnlineAtMs = it }
                if (nowMs - recoveredAtMs >= TRANSIENT_DOWNLOAD_NETWORK_SETTLE_MS) {
                    return
                }
            } else {
                recoveredOnlineAtMs = null
            }
            val nextSliceMs = remainingMs.coerceAtMost(DOWNLOAD_RETRY_POLL_SLICE_MS)
            val wakeSignalResult = withTimeoutOrNull(nextSliceMs.milliseconds) {
                version.first { version ->
                    version != observedWakeSignalVersion
                }
            }
            if (wakeSignalResult != null) {
                observedWakeSignalVersion = wakeSignalResult
                if (
                    !startedOffline ||
                        hasConfirmedInternetNow ||
                        context.hasConfirmedInternetAccess()
                ) {
                    if (!startedOffline) {
                        return
                    }
                    val wakeAtMs = System.currentTimeMillis()
                    val recoveredAtMs = recoveredOnlineAtMs ?: wakeAtMs.also { recoveredOnlineAtMs = it }
                    if (wakeAtMs - recoveredAtMs >= TRANSIENT_DOWNLOAD_NETWORK_SETTLE_MS) {
                        return
                    }
                    continue
                }
            }
            remainingMs -= nextSliceMs
        }
        cancellation.ensureSongDownloadNotCancelled(
            songKey = songKey,
            stage = "retry_wait",
            batchSessionId = batchSessionId,
            attemptId = attemptId,
            operationId = operationId
        )
    }
}
