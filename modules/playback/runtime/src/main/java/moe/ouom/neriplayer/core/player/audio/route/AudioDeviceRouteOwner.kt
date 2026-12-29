package moe.ouom.neriplayer.core.player.audio.route

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.isBluetoothOutputType
import moe.ouom.neriplayer.core.player.audio.isHeadsetLikeOutput
import moe.ouom.neriplayer.core.player.audio.isMediaSink
import moe.ouom.neriplayer.core.player.audio.isUsbOutputType
import moe.ouom.neriplayer.core.player.audio.mediaDeviceType
import moe.ouom.neriplayer.core.player.audio.mediaPortId
import moe.ouom.neriplayer.core.player.audio.requiresDisconnectConfirmation
import moe.ouom.neriplayer.data.model.playback.AudioDevice
import moe.ouom.neriplayer.core.player.policy.audio.bluetoothDisconnectSampleDelayMs
import moe.ouom.neriplayer.core.player.policy.audio.isBluetoothDisconnectTransient
import moe.ouom.neriplayer.core.player.policy.audio.shouldConfirmBluetoothDisconnect
import moe.ouom.neriplayer.core.player.policy.usb.shouldDeferUsbExclusiveNoisyRouteToNativePath
import moe.ouom.neriplayer.core.player.policy.usb.shouldStopUsbExclusivePlaybackForNoisyRoute
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState
import moe.ouom.neriplayer.data.ltw.playback.shouldMuteListenTogetherListenerForAudioRouteLoss
import moe.ouom.neriplayer.data.ltw.playback.shouldMuteListenTogetherListenerForOutputDisconnect
import kotlin.time.Duration.Companion.milliseconds

internal data class AudioDeviceRouteSnapshot(
    val initialized: Boolean,
    val isPlaying: Boolean,
    val playWhenReady: Boolean,
    val resumeRequested: Boolean,
    val usbExclusiveEnabled: Boolean,
    val allowMixedPlayback: Boolean,
    val stopOnBluetoothDisconnect: Boolean,
    val listenTogetherActive: Boolean,
    val listenTogetherController: Boolean,
    val interruptedUsbPlayback: Boolean
)

internal interface AudioDeviceRoutePort {
    fun snapshot(): AudioDeviceRouteSnapshot
    fun ensureInitialized()
    fun readCurrentDevice(refreshConnections: Boolean = false, previous: AudioDevice? = null): AudioDevice
    fun publishCurrentDevice(device: AudioDevice)
    fun registerCallback(callback: AudioDeviceCallback)
    fun unregisterCallback(callback: AudioDeviceCallback)
    fun logDeviceCallback(reason: String, devices: Array<out AudioDeviceInfo>?)
    fun logSnapshot(reason: String)
    fun nativeState(): UsbExclusiveNativeState
    fun nativeOpenGateReason(): String?
    fun forceSystemFallback(reason: String)
    fun clearForcedSystemFallback()
    fun deferNativeOpen(reason: String, delayMs: Long)
    fun muteListenTogetherListener(): Boolean
    fun suppressPlayback(reason: String)
    fun pausePlayback(reason: String)
    fun dropWaitingPlayback()
    fun stopUsbPlayback(reason: String)
    fun applyUsbPolicy(reconfigureSink: Boolean)
    fun scheduleUsbResumeAfterAttach(reason: String)
    fun restorePlayback(reason: String)
}

internal class AudioDeviceRouteOwner(
    private val scope: CoroutineScope,
    private val port: AudioDeviceRoutePort,
    elapsedMs: () -> Long = SystemClock::elapsedRealtime
) {
    private val listenerLoss = ListenerOutputLoss(elapsedMs)
    private var currentDevice: AudioDevice? = null
    private var callback: AudioDeviceCallback? = null
    private var bluetoothDisconnectPauseJob: Job? = null

    fun register() {
        listenerLoss.clear()
        val initial = port.readCurrentDevice(refreshConnections = true)
        publish(initial)
        NPLogger.d("NERI-PlayerManager", "setupAudioDeviceCallback(): initialDevice=${initial.type}")
        port.logSnapshot("setup_initial")
        val registered = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                if (callback !== this) return
                logCallbackDevices("audioDevicesAdded", addedDevices)
                port.logDeviceCallback("audioDevicesAdded", addedDevices)
                onDeviceChange(addedDevices.containsUsbOutput())
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                if (callback !== this) return
                logCallbackDevices("audioDevicesRemoved", removedDevices)
                port.logDeviceCallback("audioDevicesRemoved", removedDevices)
                onDeviceChange(usbTopologyChanged = removedDevices.containsUsbOutput()) { previous ->
                    removedDevices.orEmpty().any { it.matchesOutput(previous) }
                }
            }
        }
        callback = registered
        port.registerCallback(registered)
        NPLogger.d("NERI-PlayerManager", "setupAudioDeviceCallback(): callback registered")
    }

    private fun logCallbackDevices(reason: String, devices: Array<out AudioDeviceInfo>?) {
        val received = devices?.asList().orEmpty()
        val description = received.joinToString { it.mediaDeviceType.toString() }
        NPLogger.d("NERI-PlayerManager", "$reason(): count=${received.size}, devices=$description")
    }

    private fun Array<out AudioDeviceInfo>?.containsUsbOutput(): Boolean =
        this?.any(::isUsbSink) == true

    private fun isUsbSink(device: AudioDeviceInfo?): Boolean = device.isMediaSink() && isUsbOutputType(device.mediaDeviceType)

    private fun AudioDeviceInfo?.matchesOutput(previous: AudioDevice): Boolean {
        // 同型号耳机可能同名，只有本次连接的端口才能证明原输出已被移除
        return this != null && isMediaSink() && previous.usesPort(mediaDeviceType, mediaPortId())
    }

    fun release() {
        listenerLoss.clear()
        val previous = callback
        callback = null
        previous?.let(port::unregisterCallback)
        cancelBluetoothDisconnectPause()
    }

    fun cancelBluetoothDisconnectPause() {
        bluetoothDisconnectPauseJob?.cancel()
        bluetoothDisconnectPauseJob = null
    }

    fun onAudioBecomingNoisy(): Boolean {
        port.ensureInitialized()
        val state = port.snapshot()
        if (!state.initialized) {
            NPLogger.d("NERI-PlayerManager", "handleAudioBecomingNoisy(): ignored because manager is not initialized")
            return false
        }
        val device = currentDevice
        if (port.muteListenTogetherListener()) {
            NPLogger.d("NERI-PlayerManager", "handleAudioBecomingNoisy(): mute Listen Together listener without pausing")
            port.suppressPlayback("listen_together_becoming_noisy")
            return true
        }
        if (deferNoisyToNativeRoute(state, device)) return false
        if (stopUsbOnNoisyRoute(state, device)) return true
        return handleSystemNoisyRoute(state, device)
    }

    private fun deferNoisyToNativeRoute(state: AudioDeviceRouteSnapshot, device: AudioDevice?): Boolean {
        val native = port.nativeState()
        val defer = shouldDeferUsbExclusiveNoisyRouteToNativePath(
                usbExclusivePlaybackEnabled = state.usbExclusiveEnabled,
                allowMixedPlaybackEnabled = state.allowMixedPlayback,
                routeIsUsbOutput = device?.type?.let(::isUsbOutputType) == true,
                nativePlayerPcmActive = native.opened && native.source == "player_pcm"
            )
        if (defer) {
            NPLogger.d(
                "NERI-UsbExclusive",
                "defer noisy-route broadcast to active native USB path: streaming=${native.streaming} handle=${native.handle}"
            )
        }
        return defer
    }

    private fun stopUsbOnNoisyRoute(state: AudioDeviceRouteSnapshot, device: AudioDevice?): Boolean {
        if (!shouldStopUsbNoisyRoute(state, device, state.playbackActiveForNoisyRoute())) return false
        NPLogger.w("NERI-UsbExclusive", "stop USB exclusive playback after noisy route event: device=${device?.type}")
        port.stopUsbPlayback("usb_audio_route_noisy")
        return true
    }

    private fun handleSystemNoisyRoute(state: AudioDeviceRouteSnapshot, device: AudioDevice?): Boolean {
        if (!state.playbackActiveForNoisyRoute()) {
            NPLogger.d("NERI-PlayerManager", "handleAudioBecomingNoisy(): ignored because playback is already paused")
            return false
        }
        if (shouldIgnoreUsbSystemNoisyRoute(state, device?.type)) return false
        return handleActiveSystemNoisyRoute(state, device)
    }

    private fun handleActiveSystemNoisyRoute(state: AudioDeviceRouteSnapshot, device: AudioDevice?): Boolean {
        if (device != null && requiresDisconnectConfirmation(device.type)) return handleBluetoothNoisyRoute(state, device)
        port.suppressPlayback("becoming_noisy_immediate")
        port.pausePlayback("becoming_noisy_immediate")
        return true
    }

    private fun handleBluetoothNoisyRoute(state: AudioDeviceRouteSnapshot, device: AudioDevice): Boolean {
        if (!shouldPauseForBluetoothDisconnect(state, device, null)) return false
        schedulePauseForBluetoothDisconnect(device, "becoming_noisy")
        return true
    }

    /** 首条音轨校准连接列表的推断，之后重建音轨也要检查断连 */
    fun onPlaybackRouteChanged(initial: Boolean) {
        if (callback == null || bluetoothDisconnectPauseJob != null) return
        val state = port.snapshot()
        if (state.usbExclusiveEnabled && port.nativeState().ownsPlayerOutput()) return
        val previous = currentDevice
        val next = port.readCurrentDevice(previous = previous)
        if (previous == next) return
        publish(next)
        if (initial) {
            listenerLoss.clear()
            return
        }
        if (listenerLoss.shouldMute(state, previous, next) { false }) {
            muteDisconnectedListener()
        } else {
            reconcilePlaybackAfterRouteChange(state, previous, next)
        }
    }

    fun onDeviceChange(usbTopologyChanged: Boolean, wasRemoved: (AudioDevice) -> Boolean = { false }) {
        val previous = currentDevice
        val next = port.readCurrentDevice(refreshConnections = true, previous = previous)
        publish(next)
        val routeChanged = previous != next
        val state = port.snapshot()
        val reconfigureSink = shouldReconfigureUsbPolicy(state, routeChanged || usbTopologyChanged)
        val listenerDisconnected = listenerLoss.shouldMute(state, previous, next, wasRemoved)
        if (listenerDisconnected) muteDisconnectedListener()
        if (interceptUsbRoute(state, previous, next, reconfigureSink, usbTopologyChanged)) return
        applyAndroidRoute(state, previous, next, reconfigureSink)
        // 无关设备回调不能提前解除蓝牙断连确认期间的静音
        if (routeChanged && !listenerDisconnected) reconcilePlaybackAfterRouteChange(state, previous, next)
    }

    private fun muteDisconnectedListener() {
        cancelBluetoothDisconnectPause()
        port.suppressPlayback("listen_together_output_disconnect")
    }

    private fun interceptUsbRoute(
        state: AudioDeviceRouteSnapshot,
        previous: AudioDevice?,
        next: AudioDevice,
        reconfigureSink: Boolean,
        usbTopologyChanged: Boolean
    ): Boolean {
        if (handlePhysicalUsbDetach(state, next)) return true
        if (ignoreNativeOwnedRoute(state, previous, next, usbTopologyChanged)) return true
        if (resumeInterruptedUsb(state, next, reconfigureSink)) return true
        return handleUsbRouteJitter(state, previous, next)
    }

    private fun handlePhysicalUsbDetach(state: AudioDeviceRouteSnapshot, next: AudioDevice): Boolean {
        if (!state.usbExclusiveEnabled || isUsbOutputType(next.type)) return false
        if (port.nativeOpenGateReason()?.contains("usb_device_detached", ignoreCase = true) == true) {
            port.forceSystemFallback("usb_device_detached")
            return true
        }
        return false
    }

    private fun ignoreNativeOwnedRoute(
        state: AudioDeviceRouteSnapshot,
        previous: AudioDevice?,
        next: AudioDevice,
        usbTopologyChanged: Boolean
    ): Boolean {
        if (!state.usbExclusiveEnabled) return false
        val native = port.nativeState()
        if (state.nativeOwnsUsbRoute(native)) {
            NPLogger.d(
                "NERI-UsbExclusive",
                "ignore Android route churn while native USB owns the device: " +
                    "previous=${previous?.type} next=${next.type} topology=$usbTopologyChanged"
            )
            return true
        }
        return false
    }

    private fun resumeInterruptedUsb(
        state: AudioDeviceRouteSnapshot,
        next: AudioDevice,
        reconfigureSink: Boolean
    ): Boolean {
        if (!state.canResumeInterruptedUsb(next.type)) return false
        port.clearForcedSystemFallback()
        port.applyUsbPolicy(reconfigureSink)
        port.scheduleUsbResumeAfterAttach("audio_device_added")
        port.logSnapshot("usb_device_reattach")
        return true
    }

    private fun handleUsbRouteJitter(
        state: AudioDeviceRouteSnapshot,
        previous: AudioDevice?,
        next: AudioDevice
    ): Boolean {
        if (!shouldTreatAsUsbRouteJitter(state, previous, next)) return false
        cancelBluetoothDisconnectPause()
        port.deferNativeOpen("route_jitter", ROUTE_JITTER_REOPEN_COOLDOWN_MS)
        port.restorePlayback("usb_exclusive_route_jitter")
        return true
    }

    private fun applyAndroidRoute(
        state: AudioDeviceRouteSnapshot,
        previous: AudioDevice?,
        next: AudioDevice,
        reconfigureSink: Boolean
    ) {
        // 即使不重建 sink，重复应用 USB 策略也会重算 offload 并重置首选设备
        if (state.usbExclusiveEnabled) {
            if (reconfigureSink) port.clearForcedSystemFallback()
            port.applyUsbPolicy(reconfigureSink)
        }
        port.logSnapshot("device_change")
        NPLogger.d(
            "NERI-PlayerManager",
            "handleDeviceChange(): ${previous?.type} -> ${next.type}, isPlaying=${state.isPlaying}"
        )
    }

    private fun reconcilePlaybackAfterRouteChange(
        state: AudioDeviceRouteSnapshot,
        previous: AudioDevice?,
        next: AudioDevice
    ) {
        if (dropsWaitingPlaybackOnDisconnect(state, previous?.type, next.type)) port.dropWaitingPlayback()
        if (shouldPauseForBluetoothDisconnect(state, previous, next)) {
            schedulePauseForBluetoothDisconnect(previous, "device_changed_to_${next.type}")
        } else if (shouldPauseForImmediateOutputDisconnect(state, previous, next)) {
            cancelBluetoothDisconnectPause()
            port.suppressPlayback("immediate_output_disconnect")
            port.pausePlayback("immediate_output_disconnect")
        } else if (next.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
            cancelBluetoothDisconnectPause()
            port.restorePlayback("device_changed_to_${next.type}")
        }
    }

    private fun publish(device: AudioDevice) {
        currentDevice = device
        port.publishCurrentDevice(device)
    }

    private fun shouldStopUsbNoisyRoute(state: AudioDeviceRouteSnapshot, device: AudioDevice?, active: Boolean): Boolean =
        shouldStopUsbExclusivePlaybackForNoisyRoute(
            usbExclusivePlaybackEnabled = state.usbExclusiveEnabled,
            allowMixedPlaybackEnabled = state.allowMixedPlayback,
            routeIsUsbOutput = device?.type?.let(::isUsbOutputType) == true,
            playbackActive = active
        )

    private fun shouldPauseForImmediateOutputDisconnect(
        state: AudioDeviceRouteSnapshot,
        previous: AudioDevice?,
        next: AudioDevice?
    ): Boolean = pausesForImmediateOutputDisconnect(state, previous?.type, next?.type)

    private fun shouldTreatAsUsbRouteJitter(
        state: AudioDeviceRouteSnapshot,
        previous: AudioDevice?,
        next: AudioDevice?
    ): Boolean = treatsAsUsbRouteJitter(state, previous, next)

    private fun shouldPauseForBluetoothDisconnect(
        state: AudioDeviceRouteSnapshot,
        previous: AudioDevice?,
        next: AudioDevice?
    ): Boolean = pausesForBluetoothDisconnect(state, previous?.type, next?.type)

    private fun schedulePauseForBluetoothDisconnect(previous: AudioDevice?, reason: String) {
        if (previous == null || !requiresDisconnectConfirmation(previous.type)) return
        cancelBluetoothDisconnectPause()
        port.suppressPlayback("bluetooth_disconnect_pending")
        bluetoothDisconnectPauseJob = scope.launch {
            val restoreReason = sampleBluetoothDisconnect(previous, reason)
            bluetoothDisconnectPauseJob = null
            NPLogger.d("NERI-PlayerManager", "bluetooth disconnect check finished: from=${previous.type}, reason=$reason, restoreReason=$restoreReason")
            if (restoreReason != null) {
                port.restorePlayback(restoreReason)
                return@launch
            }
            port.suppressPlayback("bluetooth_disconnect_confirmed:$reason")
            port.pausePlayback("bluetooth_disconnect_confirmed:$reason")
        }
    }

    /** 返回恢复输出的原因；确认断开时返回 null */
    private suspend fun sampleBluetoothDisconnect(previous: AudioDevice, reason: String): String? {
        val sampledRoutesAreBluetooth = mutableListOf<Boolean>()
        while (!isBluetoothDisconnectTransient(sampledRoutesAreBluetooth)) {
            delay(bluetoothDisconnectSampleDelayMs(sampledRoutesAreBluetooth.size).milliseconds)
            val state = port.snapshot()
            if (!state.stopOnBluetoothDisconnect || !state.playbackActiveForNoisyRoute()) {
                return "bluetooth_disconnect_canceled:$reason"
            }
            val confirmed = port.readCurrentDevice(previous = currentDevice)
            publish(confirmed)
            if (!isBluetoothOutputType(confirmed.type) && confirmed.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                return "bluetooth_disconnect_rerouted:${confirmed.type}"
            }
            sampledRoutesAreBluetooth += isBluetoothOutputType(confirmed.type)
            if (shouldConfirmBluetoothDisconnect(
                    stopOnBluetoothDisconnectEnabled = state.stopOnBluetoothDisconnect,
                    playbackActive = state.playbackActiveForNoisyRoute(),
                    previousRouteWasBluetooth = requiresDisconnectConfirmation(previous.type),
                    sampledRoutesAreBluetooth = sampledRoutesAreBluetooth
                )) {
                return null
            }
        }
        return "bluetooth_disconnect_transient:$reason"
    }

    private companion object {
        const val ROUTE_JITTER_REOPEN_COOLDOWN_MS = 4_000L
    }
}

private fun AudioDevice.usesPort(outputType: Int, id: Int?): Boolean =
    type == outputType && portId != null && portId == id

private fun AudioDevice.changedOutputTo(other: AudioDevice): Boolean =
    type != other.type || (portId != null && other.portId != null && portId != other.portId)

// 系统可能先切换音轨，也可能先报告耳机移除，只在短时间内配对这两条通知
private class ListenerOutputLoss(private val elapsedMs: () -> Long) {
    private class Pending(val source: AudioDevice, val removed: Boolean, val timeMs: Long) {
        fun recentAt(now: Long): Pending? = takeIf { now - timeMs in 0L..CALLBACK_PAIR_WINDOW_MS }

        fun completes(previous: AudioDevice, next: AudioDevice, wasRemoved: (AudioDevice) -> Boolean): Boolean {
            if (!source.changedOutputTo(next)) return false
            // 移除时已核对过端口，切换途中的同类匿名路由不能推翻这次确认
            if (removed) return !source.changedOutputTo(previous)
            return !previous.changedOutputTo(next) && wasRemoved(source)
        }
    }

    private var pending: Pending? = null

    fun clear() {
        pending = null
    }

    fun shouldMute(
        state: AudioDeviceRouteSnapshot,
        previous: AudioDevice?,
        next: AudioDevice,
        wasRemoved: (AudioDevice) -> Boolean
    ): Boolean {
        val listener = shouldMuteListenTogetherListenerForAudioRouteLoss(
            state.listenTogetherActive, state.listenTogetherController
        )
        if (!listener || previous == null) {
            clear()
            return false
        }
        val now = elapsedMs()
        if (pending?.recentAt(now)?.completes(previous, next, wasRemoved) == true) {
            clear()
            return true
        }
        return observeChange(state, previous, next, wasRemoved(previous), now)
    }

    private fun observeChange(
        state: AudioDeviceRouteSnapshot,
        previous: AudioDevice,
        next: AudioDevice,
        removed: Boolean,
        now: Long
    ): Boolean {
        val headset = isHeadsetLikeOutput(previous.type)
        val changed = previous.changedOutputTo(next)
        val mute = shouldMuteListenTogetherListenerForOutputDisconnect(
            listenTogetherActive = state.listenTogetherActive,
            isCurrentUserController = state.listenTogetherController,
            previousRouteWasHeadsetLike = headset,
            newRouteIsBuiltinSpeaker = next.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            outputDeviceRemoved = removed,
            routeChanged = changed
        )
        if (mute) {
            clear()
        } else if (headset && (changed || removed)) {
            pending = Pending(previous, removed, now)
        } else if (changed) {
            clear()
        }
        return mute
    }

    private companion object {
        const val CALLBACK_PAIR_WINDOW_MS = 1_500L
    }
}
