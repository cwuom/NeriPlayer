package moe.ouom.neriplayer.core.player.usb.session

import java.nio.ByteBuffer
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.usb.transport.UsbExclusiveIoGate
import moe.ouom.neriplayer.core.player.usb.transport.UsbExclusiveNativeBridge
import moe.ouom.neriplayer.core.player.usb.transport.isBenignBackpressure
import moe.ouom.neriplayer.core.player.usb.transport.usbRuntimeMetrics
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState

/**
 * 往已经打开的播放会话里写 PCM，并读它的进度
 *
 * 播放线程每隔几毫秒就会进来一次，所以不拿会话锁，只在 [ioGate] 放行时写。
 * 会话可能随时被停止或重开，结果只合并进仍是同一个句柄的 [state]
 */
internal class PlayerPcmTransfer(
    private val state: MutableStateFlow<UsbExclusiveNativeState>,
    private val ioGate: UsbExclusiveIoGate,
    private val reports: PlayerPcmReports,
    private val native: PlayerPcmNative,
    private val elapsedRealtimeMs: () -> Long
) {
    fun write(handle: Long, buffer: ByteBuffer, offset: Int, size: Int, volume: Float): Int {
        if (!ioGate.tryEnterWrite()) return 0
        try {
            if (!state.value.isOpenPlayerPcm(handle)) return 0
            val written = native.write(handle, buffer, offset, size, volume)
            val nowMs = elapsedRealtimeMs()
            if (written <= 0 || written < size) onShortWrite(handle, size, written, nowMs) else onFullWrite(handle, nowMs)
            return written
        } finally {
            ioGate.exitWrite()
        }
    }

    /** 输入结束时把重采样器压着的尾部写进原生队列；队列放不下时返回 false，可以稍后重试 */
    fun drain(handle: Long): Boolean {
        if (!ioGate.tryEnterWrite()) return false
        try {
            return state.value.isOpenPlayerPcm(handle) && native.drain(handle)
        } finally {
            ioGate.exitWrite()
        }
    }

    fun reportForWritePlanning(handle: Long): String {
        val current = state.value
        if (!current.isOpenPlayerPcm(handle)) return current.runtimeReport
        return reports.latestFor(handle) ?: current.runtimeReport
    }

    fun completedFrames(handle: Long): Long = if (isPlayerSession(handle)) native.completedFrames(handle) else 0L

    fun queuedFrames(handle: Long): Long = if (isPlayerSession(handle)) native.queuedFrames(handle) else 0L

    fun freeBytes(handle: Long): Long? = if (state.value.isOpenPlayerPcm(handle)) native.freeBytes(handle) else null

    private fun isPlayerSession(handle: Long): Boolean = state.value.let { it.handle == handle && it.source == "player_pcm" }

    private fun onShortWrite(handle: Long, size: Int, written: Int, nowMs: Long) {
        val report = native.runtimeReport(handle)
        reports.remember(handle, report)
        reports.sampledAt(nowMs)
        val completed = native.completedFrames(handle)
        val queued = native.queuedFrames(handle)
        state.publishPlayerPcmProgress(handle) {
            it.copy(completedAudioFrames = completed, queuedAudioFrames = queued).withRuntimeReport(report)
        }
        if (report.usbRuntimeMetrics().isBenignBackpressure) {
            if (reports.takeBackpressureLogTurn(nowMs)) {
                NPLogger.d(
                    TAG,
                    "writePlayerPcm(): native queue backpressure handle=$handle requested=$size written=$written report=$report"
                )
            }
        } else if (reports.takeShortWriteLogTurn(nowMs)) {
            NPLogger.w(TAG, "writePlayerPcm(): short write handle=$handle requested=$size written=$written report=$report")
        }
    }

    private fun onFullWrite(handle: Long, nowMs: Long) {
        val shouldEmitState = reports.shouldEmitState(nowMs)
        val shouldSampleReport = reports.shouldSample(nowMs)
        if (!shouldEmitState && !shouldSampleReport) return
        val completed = native.completedFrames(handle)
        val queued = native.queuedFrames(handle)
        val freeBytes = native.freeBytes(handle)
        val report = if (shouldSampleReport) native.runtimeReport(handle) else null
        if (report != null) {
            reports.remember(handle, report)
            reports.sampledAt(nowMs)
        }
        state.publishPlayerPcmProgress(handle) { latest ->
            val updated = latest.copy(completedAudioFrames = completed, queuedAudioFrames = queued)
                .withLivePlayerPcmFreeBytes(freeBytes)
            if (report == null) updated else updated.withRuntimeReport(report)
        }
        if (shouldEmitState) reports.stateEmittedAt(nowMs)
    }

    private companion object {
        const val TAG = "NERI-UsbExclusiveNative"
    }
}

/** 写入和读进度用到的原生调用 */
internal interface PlayerPcmNative {
    fun write(handle: Long, buffer: ByteBuffer, offset: Int, size: Int, volume: Float): Int
    fun drain(handle: Long): Boolean
    fun completedFrames(handle: Long): Long
    fun queuedFrames(handle: Long): Long
    fun freeBytes(handle: Long): Long?
    fun runtimeReport(handle: Long): String
}

internal object BridgePlayerPcmNative : PlayerPcmNative {
    override fun write(handle: Long, buffer: ByteBuffer, offset: Int, size: Int, volume: Float): Int =
        UsbExclusiveNativeBridge.writePlayerPcm(handle = handle, buffer = buffer, offset = offset, size = size, volume = volume)

    override fun drain(handle: Long): Boolean = UsbExclusiveNativeBridge.drainPlayerPcm(handle)
    override fun completedFrames(handle: Long): Long = UsbExclusiveNativeBridge.completedAudioFrames(handle)
    override fun queuedFrames(handle: Long): Long = UsbExclusiveNativeBridge.queuedPlayerFrames(handle)
    override fun freeBytes(handle: Long): Long? = UsbExclusiveNativeBridge.playerPcmFreeBytes(handle)
    override fun runtimeReport(handle: Long): String = UsbExclusiveNativeBridge.runtimeReport(handle)
}
