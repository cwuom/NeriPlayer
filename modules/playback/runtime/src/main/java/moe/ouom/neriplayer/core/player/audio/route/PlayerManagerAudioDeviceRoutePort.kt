package moe.ouom.neriplayer.core.player.audio.route


import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.isBluetoothOutputType
import moe.ouom.neriplayer.core.player.audio.isUsbOutputType
import moe.ouom.neriplayer.core.player.audio.isWiredOutputType
import moe.ouom.neriplayer.core.player.audio.mediaDeviceType
import moe.ouom.neriplayer.core.player.audio.mediaPortId
import moe.ouom.neriplayer.core.player.audio.mediaProductName
import moe.ouom.neriplayer.core.player.debug.UsbExclusiveDebugLogger
import moe.ouom.neriplayer.data.model.playback.AudioDevice
import moe.ouom.neriplayer.core.player.usb.path.UsbExclusiveAudioPathTracker
import moe.ouom.neriplayer.core.player.usb.session.UsbExclusiveSessionController
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState

internal object PlayerManagerAudioDeviceRoutePort : AudioDeviceRoutePort {
    private fun audioManager(): AudioManager? = try {
        PlayerManager.application.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    } catch (_: RuntimeException) {
        null
    }

    override fun snapshot(): AudioDeviceRouteSnapshot = AudioDeviceRouteSnapshot(
        initialized = PlayerManager.initialized,
        isPlaying = PlayerManager.isPlayingFlow.value,
        playWhenReady = PlayerManager.playWhenReadyFlow.value,
        resumeRequested = PlayerManager.resumePlaybackRequested,
        usbExclusiveEnabled = PlayerManager.usbExclusivePlaybackEnabled,
        allowMixedPlayback = PlayerManager.playerPreferences.output.allowMixedPlaybackEnabled,
        stopOnBluetoothDisconnect = PlayerManager.playerPreferences.output.stopOnBluetoothDisconnectEnabled,
        listenTogetherActive = PlayerManager.isListenTogetherActive(),
        listenTogetherController = PlayerManager.isCurrentUserControllerInListenTogether(),
        interruptedUsbPlayback = PlayerManager.usbExclusiveInterruptedPlaybackIntent != null
    )

    override fun ensureInitialized() {
        PlayerManager.ensureInitialized()
    }

    override fun readCurrentDevice(refreshConnections: Boolean): AudioDevice {
        val routed = PlayerManager.runtimeSession.audioOutputRouteMonitor?.routedMediaDevices()
        val usb = preferConnectedUsb(routed != null)
        val devices = if (refreshConnections || usb || routed == null) {
            connectedOutputs(refreshConnections)
        } else emptyArray()
        val selected = preferredOutputDevice(devices, usb, routed)
        val candidates = if (usb || routed == null) devices.asList() else routed
        return toAudioDevice(selected, candidates)
    }

    private fun toAudioDevice(selected: AudioDeviceInfo?, candidates: List<AudioDeviceInfo>): AudioDevice {
        val type = selected.mediaDeviceType
        if (selected == null || type == AudioDeviceInfo.TYPE_UNKNOWN) {
            return AudioDevice(PlayerManager.getLocalizedString(CoreCommonR.string.device_speaker), AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        }
        // 同类设备不止一台时，候选列表的先后顺序无法证明实际端口
        val portId = if (candidates.count { it.mediaDeviceType == type } == 1) selected.mediaPortId() else null
        return AudioDevice(outputName(selected, type), type, portId)
    }

    // 独占偏好打开时也可能由系统出声，只有接管或等待重连时才覆盖已知的媒体路由
    private fun preferConnectedUsb(hasMediaRoute: Boolean): Boolean {
        if (!PlayerManager.usbExclusivePlaybackEnabled) return false
        if (!hasMediaRoute || nativeState().ownsPlayerOutput()) return true
        return !PlayerManager.playerPreferences.output.allowMixedPlaybackEnabled &&
            PlayerManager.usbExclusiveInterruptedPlaybackIntent != null
    }

    private fun outputName(device: AudioDeviceInfo, type: Int): String = when {
        isBluetoothOutputType(type) -> device.mediaProductName()
            ?: PlayerManager.getLocalizedString(CoreCommonR.string.device_bluetooth_headset)
        isUsbOutputType(type) -> device.mediaProductName()
            ?: PlayerManager.getLocalizedString(CoreCommonR.string.device_usb_audio)
        isWiredOutputType(type) -> PlayerManager.getLocalizedString(CoreCommonR.string.device_wired_headset)
        else -> device.mediaProductName() ?: PlayerManager.getLocalizedString(CoreCommonR.string.device_external_audio)
    }

    private fun connectedOutputs(refreshConnections: Boolean): Array<AudioDeviceInfo> {
        val devices = readOutputs()
        if (refreshConnections) {
            val bluetooth = devices?.any { mayReceiveBluetoothLyrics(it.mediaDeviceType) } ?: true
            PlayerManager.nowPlaying.publishBluetoothOutputConnected(bluetooth)
        }
        return devices ?: emptyArray()
    }

    private fun mayReceiveBluetoothLyrics(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_UNKNOWN || isBluetoothOutputType(type)

    private fun readOutputs(): Array<AudioDeviceInfo>? = try {
        audioManager()?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    } catch (error: RuntimeException) {
        NPLogger.w("NERI-PlayerManager", "read audio outputs failed", error)
        null
    }

    override fun publishCurrentDevice(device: AudioDevice) {
        PlayerManager.nowPlaying.publishAudioDevice(device)
    }

    override fun registerCallback(callback: AudioDeviceCallback) {
        try {
            val manager = audioManager() ?: return PlayerManager.nowPlaying.publishBluetoothOutputConnected(true)
            manager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        } catch (error: RuntimeException) {
            PlayerManager.nowPlaying.publishBluetoothOutputConnected(true)
            NPLogger.w("NERI-PlayerManager", "register audio output callback failed", error)
        }
    }

    override fun unregisterCallback(callback: AudioDeviceCallback) {
        runCatching { audioManager()?.unregisterAudioDeviceCallback(callback) }
            .onFailure { NPLogger.w("NERI-PlayerManager", "release(): unregisterAudioDeviceCallback failed", it) }
    }

    override fun logDeviceCallback(reason: String, devices: Array<out AudioDeviceInfo>?) {
        UsbExclusiveDebugLogger.logAudioDeviceCallback(reason, devices)
    }

    override fun logSnapshot(reason: String) {
        UsbExclusiveDebugLogger.logSnapshot(
            context = PlayerManager.application,
            audioManager = audioManager() ?: return,
            reason = reason,
            enabled = PlayerManager.usbExclusivePlaybackEnabled
        )
    }

    override fun nativeState(): UsbExclusiveNativeState = UsbExclusiveSessionController.state.value
    override fun nativeOpenGateReason(): String? = UsbExclusiveSessionController.playerPcmOpenGateReason()

    override fun forceSystemFallback(reason: String) {
        UsbExclusiveAudioPathTracker.forceSystemFallback(reason)
    }

    override fun clearForcedSystemFallback() {
        UsbExclusiveAudioPathTracker.clearForcedSystemFallback()
    }

    override fun deferNativeOpen(reason: String, delayMs: Long) {
        UsbExclusiveSessionController.deferPlayerPcmOpen(reason, delayMs)
    }

    override fun muteListenTogetherListener(): Boolean =
        PlayerManager.shouldMuteListenTogetherListenerForAudioRouteLoss()

    override fun suppressPlayback(reason: String) {
        PlayerManager.playbackVolume.suppressPlaybackForAudioRouteLoss(reason)
    }

    override fun pausePlayback(reason: String) {
        PlayerManager.playbackTransport.pauseForAudioRouteLoss(reason)
    }

    override fun stopUsbPlayback(reason: String) {
        PlayerManager.usbPlaybackRouteOwner.stopAfterNativeFailure(reason)
    }

    override fun applyUsbPolicy(reconfigureSink: Boolean) {
        PlayerManager.usbPlaybackRouteOwner.applyPolicy(reconfigureSink = reconfigureSink)
    }

    override fun scheduleUsbResumeAfterAttach(reason: String) {
        PlayerManager.usbInterruptedPlaybackOwner.scheduleResumeAfterDeviceAttach(reason)
    }

    override fun restorePlayback(reason: String) {
        PlayerManager.playbackVolume.restorePlaybackAfterTransientAudioRouteLoss(reason)
    }
}
