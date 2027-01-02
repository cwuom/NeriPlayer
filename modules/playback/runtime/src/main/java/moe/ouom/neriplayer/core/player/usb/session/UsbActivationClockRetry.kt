package moe.ouom.neriplayer.core.player.usb.session

import moe.ouom.neriplayer.core.player.usb.sink.ResolvedUsbOutputFormat
import moe.ouom.neriplayer.core.player.usb.transport.booleanField
import moe.ouom.neriplayer.core.player.usb.transport.valueAfter
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState

private const val CLOCK_REJECTION =
    "stream_activation_sample_rate_failed:sample_rate_readback_mismatch_requested="

// 起播后由反馈测出来的，采样率回读没能发现
private const val MEASURED_CLOCK_MISMATCH = "feedback_rate_mismatch_requested="

internal fun String.isUsbActivationClockRejection(): Boolean =
    startsWith(CLOCK_REJECTION) || startsWith(MEASURED_CLOCK_MISMATCH)

internal data class UsbSessionDevice(val id: Int, val path: String, val key: String)

// 只允许同一台设备在重新建流时换一次时钟，避免在两个都会失锁的频率间来回切换
internal class UsbActivationClockRetry {
    private class Attempt(
        val device: UsbSessionDevice,
        val input: String,
        val rejected: Int,
        val reported: Int,
        val startedMs: Long,
        var pending: Boolean = true
    )

    private var session = 0L
    private var allowedRates = emptySet<Int>()
    private var attempt: Attempt? = null

    fun opened(handle: Long, candidates: List<ResolvedUsbOutputFormat>) {
        if (handle == 0L) return
        session = handle
        allowedRates = candidates.mapTo(mutableSetOf()) { it.sampleRate }
    }

    fun request(handle: Long, state: UsbExclusiveNativeState, device: UsbSessionDevice?, nowMs: Long): Boolean {
        if (device == null || session != handle || !state.matchesPlayerSession(handle)) return false
        val actual = state.rejectedClock() ?: return false
        if (recent(nowMs)?.device == device) return false
        if (allowedRates.none { it != state.outputSampleRate }) return false
        attempt = Attempt(device, state.inputFormat, state.outputSampleRate, actual, nowMs)
        return true
    }

    private fun UsbExclusiveNativeState.rejectedClock(): Int? {
        if (transitioning || runtimeReport.booleanField("deviceOnline") != true) return null
        val error = runtimeReport.valueAfter("lastError") ?: return null
        if (error.startsWith(MEASURED_CLOCK_MISMATCH)) {
            // 播放中途失败时 streaming 不随报告更新，传输线程也可能还在收尾，只看传输是否已判定失败
            if (runtimeReport.booleanField("transportFailed") != true) return null
            return reportedRate(error, MEASURED_CLOCK_MISMATCH, outputSampleRate)
        }
        if (streaming || runtimeReport.booleanField("running") != false) return null
        return reportedRate(error, CLOCK_REJECTION, outputSampleRate)
    }

    private fun reportedRate(error: String, kind: String, requested: Int): Int? {
        val prefix = "$kind$requested/actual="
        if (!error.startsWith(prefix)) return null
        return error.substring(prefix.length).toIntOrNull()?.takeIf { it > 0 && it != requested }
    }

    fun select(
        device: UsbSessionDevice?,
        input: String,
        candidates: List<ResolvedUsbOutputFormat>,
        nowMs: Long
    ): List<ResolvedUsbOutputFormat> {
        val retry = recent(nowMs)?.takeIf { it.pending } ?: return candidates
        retry.pending = false
        if (retry.device != device) return emptyList()
        if (retry.input != input) return candidates
        return candidates.filter { it.sampleRate != retry.rejected }
            .sortedByDescending { it.sampleRate == retry.reported }
    }

    private fun recent(nowMs: Long): Attempt? =
        attempt?.takeIf { nowMs - it.startedMs in 0 until RECOVERY_WINDOW_MS }

    private companion object {
        const val RECOVERY_WINDOW_MS = 30_000L
    }
}
