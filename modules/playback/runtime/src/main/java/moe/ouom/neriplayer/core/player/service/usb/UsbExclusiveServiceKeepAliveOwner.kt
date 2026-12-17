package moe.ouom.neriplayer.core.player.service.usb

import moe.ouom.neriplayer.core.player.usb.transport.outputFrameBytes

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.policy.usb.UsbExclusiveKeepAliveProgress
import moe.ouom.neriplayer.core.player.policy.usb.evaluateUsbExclusiveKeepAliveProgress
import moe.ouom.neriplayer.core.player.policy.usb.shouldRunUsbExclusiveBackgroundAudioAnchor
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveAudioPathState
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveRuntimeMetrics
import moe.ouom.neriplayer.core.player.usb.transport.usbRuntimeMetrics
import kotlin.time.Duration.Companion.milliseconds

private const val FOREGROUND_KEEPALIVE_INTERVAL_MS = 5_000L
private const val BACKGROUND_KEEPALIVE_INTERVAL_MS = 1_000L
private const val KEEPALIVE_STALL_WARN_MS = 25_000L
private const val KEEPALIVE_STALL_RECOVERY_TICKS = 2
private const val KEEPALIVE_STARVATION_RECOVERY_TICKS = 5
private const val KEEPALIVE_LOG_INTERVAL_TICKS = 3L
private const val BACKGROUND_HEARTBEAT_EVERY_TICKS = 5

internal fun usbExclusiveKeepAliveIntervalMs(appInForeground: Boolean): Long =
    if (appInForeground) FOREGROUND_KEEPALIVE_INTERVAL_MS else BACKGROUND_KEEPALIVE_INTERVAL_MS

/**
 * 后台每秒做一次健康检查；重新声明前台和强制刷新通知按前台的 5 秒节奏即可，
 * 每秒重建通知会反复唤起 SystemUI，和音频线程抢 CPU
 */
internal fun usbExclusiveKeepAliveHeartbeatDue(appInForeground: Boolean, ticksSinceHeartbeat: Int): Boolean =
    appInForeground || ticksSinceHeartbeat >= BACKGROUND_HEARTBEAT_EVERY_TICKS

internal fun shouldReassertUsbExclusiveForegroundService(
    appInForeground: Boolean,
    foregroundStarted: Boolean,
    usbExclusivePlaybackActive: Boolean,
): Boolean = !appInForeground && foregroundStarted && usbExclusivePlaybackActive

internal interface UsbExclusiveKeepAlivePort {
    fun appInForeground(): Boolean
    fun playbackActive(): Boolean
    fun foregroundStarted(): Boolean
    fun reassertForeground(reason: String): Boolean
    fun ensureForeground(): Boolean
    fun onForegroundFailure(reason: String)
    fun startAnchor(reason: String)
    fun stopAnchor(reason: String)
    fun refreshNative()
    fun maintainWakeLock()
    fun updatePlaybackPresentation()
    fun nativeState(): UsbExclusiveNativeState
    fun pathState(): UsbExclusiveAudioPathState
    fun wakeLockHeld(): Boolean
    fun anchorDiagnostic(): String
    fun usbPlaybackEnabled(): Boolean
    fun transportActive(): Boolean
    fun recover(reason: String)
    fun elapsedRealtime(): Long
}

internal class UsbExclusiveServiceKeepAliveOwner(
    private val scope: CoroutineScope,
    private val port: UsbExclusiveKeepAlivePort,
) {
    private var loopJob: Job? = null
    private var pendingPromotion: Job? = null
    @Volatile private var closed = false
    private var tick = 0L
    private var lastTickAtMs = 0L
    private var lastNativeHandle = 0L
    private var lastCompletedFrames = -1L
    private var lastSignalBytes = -1L
    private var lastZeroFillBytes = -1L
    private var lastOutputPeak = Float.NaN
    private var stallTicks = 0
    private var ticksSinceHeartbeat = BACKGROUND_HEARTBEAT_EVERY_TICKS

    fun update(reason: String) {
        if (closed) return
        if (port.playbackActive()) {
            updateAnchor(reason)
            ensureLoop()
            return
        }
        stop("inactive:$reason")
        NPLogger.d("NERI-APS", "USB exclusive keepalive idle reason=$reason")
    }

    fun updateAnchor(reason: String) {
        if (closed) return
        val shouldRun = shouldRunUsbExclusiveBackgroundAudioAnchor(
            appInForeground = port.appInForeground(),
            serviceForeground = port.foregroundStarted(),
            usbExclusivePlaybackActive = port.playbackActive(),
        )
        if (shouldRun) port.startAnchor(reason) else port.stopAnchor(reason)
    }

    fun requestBackgroundForegroundReassert(reason: String) {
        if (closed) return
        pendingPromotion?.cancel()
        pendingPromotion = scope.launch {
            if (!closed) reassertInBackground(reason)
        }
    }

    fun cancelLoop() = stop("cancel_loop")

    fun close() {
        closed = true
        stop("service_destroy")
    }

    private fun stop(reason: String) {
        pendingPromotion?.cancel()
        pendingPromotion = null
        loopJob?.cancel()
        loopJob = null
        resetInactiveBaseline()
        port.stopAnchor(reason)
    }

    private fun reassertInBackground(reason: String) {
        if (port.appInForeground() || !port.playbackActive()) return
        val foregroundReason = "usb_background_transition:$reason"
        val foregroundReady = if (port.foregroundStarted()) {
            port.reassertForeground(foregroundReason)
        } else {
            port.ensureForeground()
        }
        if (!foregroundReady) {
            NPLogger.w("NERI-APS", "USB exclusive background foreground reassert failed: reason=$reason")
            return
        }
        loopJob?.cancel()
        loopJob = null
        lastTickAtMs = 0L
        ticksSinceHeartbeat = BACKGROUND_HEARTBEAT_EVERY_TICKS
        ensureLoop()
        runTick(alreadyPromoted = true)
    }

    private fun ensureLoop() {
        if (loopJob?.isActive == true) return
        loopJob = scope.launch {
            NPLogger.i("NERI-APS", "USB exclusive keepalive started")
            while (true) {
                delay((usbExclusiveKeepAliveIntervalMs(port.appInForeground())).milliseconds)
                if (!port.playbackActive()) {
                    NPLogger.i("NERI-APS", "USB exclusive keepalive stopped because playback is inactive")
                    stop("inactive:loop")
                    return@launch
                }
                runTick()
            }
        }
    }

    private fun resetInactiveBaseline() {
        tick = 0L
        lastTickAtMs = 0L
        lastNativeHandle = 0L
        lastCompletedFrames = -1L
        lastSignalBytes = -1L
        lastZeroFillBytes = -1L
        lastOutputPeak = Float.NaN
        stallTicks = 0
        ticksSinceHeartbeat = BACKGROUND_HEARTBEAT_EVERY_TICKS
    }

    private fun runTick(alreadyPromoted: Boolean = false) {
        val gapMs = recordTickGap(port.elapsedRealtime())
        val heartbeat = usbExclusiveKeepAliveHeartbeatDue(port.appInForeground(), ticksSinceHeartbeat)
        ticksSinceHeartbeat = if (heartbeat) 1 else ticksSinceHeartbeat + 1
        val reasserted = alreadyPromoted || (heartbeat && reassertForegroundIfNeeded())
        if (!alreadyPromoted && !port.ensureForeground()) {
            port.onForegroundFailure("usb_keepalive")
            return
        }
        updateAnchor("usb_keepalive")
        port.refreshNative()
        port.maintainWakeLock()
        if (heartbeat) port.updatePlaybackPresentation()
        val nativeState = port.nativeState()
        val pathState = port.pathState()
        val message = lazy(LazyThreadSafetyMode.NONE) {
            keepAliveDiagnostic(nativeState, pathState, gapMs, reasserted)
        }
        logKeepAliveDiagnostic(message, gapMs)
        recoverIfStalled(nativeState, pathState, message)
    }

    private fun recordTickGap(nowMs: Long): Long {
        val gapMs = if (lastTickAtMs > 0L) nowMs - lastTickAtMs else 0L
        tick += 1L
        lastTickAtMs = nowMs
        return gapMs
    }

    private fun reassertForegroundIfNeeded(): Boolean {
        val shouldReassert = shouldReassertUsbExclusiveForegroundService(
            appInForeground = port.appInForeground(),
            foregroundStarted = port.foregroundStarted(),
            usbExclusivePlaybackActive = port.playbackActive(),
        )
        return shouldReassert && port.reassertForeground("usb_keepalive")
    }

    private fun keepAliveDiagnostic(
        native: UsbExclusiveNativeState,
        path: UsbExclusiveAudioPathState,
        gapMs: Long,
        reasserted: Boolean,
    ): String {
        val level = "pcm=${native.pcmLevelBytes}/${native.pcmCapacityBytes} " +
            "free=${native.pcmFreeBytes} backpressureCurrentMs=${native.pcmBackpressureCurrentMs}"
        val signal = "signalFrames=${native.playerSignalFrames} silentFrames=${native.playerSilentFrames} " +
            "zeroFillBytes=${native.playerZeroFillBytes} peak=${native.lastOutputPeak} " +
            "channelPeaks=${native.lastChannel0OutputPeak}/${native.lastChannel1OutputPeak}"
        return "USB exclusive keepalive tick=$tick gapMs=$gapMs " +
            "path=${path.effectivePath} native=${native.source}/${native.streaming} " +
            "foregroundReasserted=$reasserted wakeLock=${port.wakeLockHeld()} " +
            "audioAnchor=${port.anchorDiagnostic()} completedFrames=${native.completedAudioFrames} " +
            "$level $signal"
    }

    private fun logKeepAliveDiagnostic(message: Lazy<String>, gapMs: Long) {
        if (gapMs > KEEPALIVE_STALL_WARN_MS) {
            NPLogger.w("NERI-APS", "${message.value} possible_background_freeze=true")
        } else if (tick % KEEPALIVE_LOG_INTERVAL_TICKS == 0L) {
            NPLogger.i("NERI-APS", message.value)
        }
    }

    private fun recoverIfStalled(
        native: UsbExclusiveNativeState,
        path: UsbExclusiveAudioPathState,
        diagnostic: Lazy<String>,
    ) {
        if (!nativePlaybackExpected(native, path)) {
            recordBaseline(native)
            stallTicks = 0
            return
        }
        val metrics = native.runtimeReport.usbRuntimeMetrics()
        if (transportStoppedUnexpectedly(native, metrics)) {
            stallTicks = 0
            NPLogger.w("NERI-APS", "USB exclusive keepalive found stopped failed transport; scheduling recovery. ${diagnostic.value}")
            port.recover("service_keepalive_transport_stopped")
            return
        }
        if (!native.streaming) {
            recordBaseline(native)
            stallTicks = 0
            return
        }
        evaluateProgress(native, metrics, diagnostic)
    }

    private fun nativePlaybackExpected(
        native: UsbExclusiveNativeState, path: UsbExclusiveAudioPathState,
    ): Boolean = port.usbPlaybackEnabled() && port.transportActive() &&
        path.effectivePath == UsbExclusiveAudioPathState.EFFECTIVE_NATIVE_USB &&
        path.sinkPlaying && native.source == "player_pcm"

    private fun transportStoppedUnexpectedly(
        native: UsbExclusiveNativeState, metrics: UsbExclusiveRuntimeMetrics,
    ): Boolean = native.opened && !native.streaming && !native.paused &&
        !native.transitioning && metrics.transportFailed == true

    private fun recordBaseline(native: UsbExclusiveNativeState) {
        lastNativeHandle = native.handle
        lastCompletedFrames = native.completedAudioFrames
        lastSignalBytes = native.playerSignalBytes
        lastZeroFillBytes = native.playerZeroFillBytes
        lastOutputPeak = native.lastOutputPeak
    }

    private fun evaluateProgress(
        native: UsbExclusiveNativeState,
        metrics: UsbExclusiveRuntimeMetrics,
        diagnostic: Lazy<String>,
    ) {
        val decision = evaluateUsbExclusiveKeepAliveProgress(
            previousHandle = lastNativeHandle,
            currentHandle = native.handle,
            previousCompletedFrames = lastCompletedFrames,
            currentCompletedFrames = native.completedAudioFrames,
            previousSignalBytes = lastSignalBytes,
            currentSignalBytes = native.playerSignalBytes,
            previousZeroFillBytes = lastZeroFillBytes,
            currentZeroFillBytes = native.playerZeroFillBytes,
            previousOutputPeak = lastOutputPeak,
            currentOutputPeak = native.lastOutputPeak,
            outputSampleRate = metrics.sampleRate ?: 0,
            outputFrameBytes = metrics.outputFrameBytes ?: 0,
            currentPcmLevelBytes = metrics.pcmLevelBytes ?: -1L,
            previousStallTicks = stallTicks,
            recoveryTicks = KEEPALIVE_STALL_RECOVERY_TICKS,
            starvationRecoveryTicks = KEEPALIVE_STARVATION_RECOVERY_TICKS,
        )
        if (decision.progress == UsbExclusiveKeepAliveProgress.COUNTER_RESET) {
            NPLogger.i("NERI-APS", "USB exclusive keepalive reset frame baseline after native counter reset: " +
                "handle=${native.handle} previous=$lastCompletedFrames current=${native.completedAudioFrames}")
        }
        recordBaseline(native)
        stallTicks = decision.stallTicks
        if (!decision.shouldRecover) return
        stallTicks = 0
        NPLogger.w("NERI-APS", "USB exclusive keepalive detected stalled native frames; scheduling recovery. ${diagnostic.value}")
        port.recover("service_keepalive_stalled")
    }
}
