package moe.ouom.neriplayer.core.player.audio.route

import android.media.AudioDeviceInfo
import moe.ouom.neriplayer.core.player.audio.effects.fromDeviceType
import moe.ouom.neriplayer.core.player.audio.isUsbOutputType
import moe.ouom.neriplayer.core.player.audio.isBluetoothOutputType
import moe.ouom.neriplayer.core.player.audio.isWiredOutputType
import moe.ouom.neriplayer.core.player.audio.mediaDeviceType
import moe.ouom.neriplayer.core.player.audio.requiresDisconnectConfirmation
import moe.ouom.neriplayer.data.model.playback.AudioDevice
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState

internal fun pausesForImmediateOutputDisconnect(
    state: AudioDeviceRouteSnapshot,
    previousType: Int?,
    nextType: Int?
): Boolean {
    if (previousType == null || !isWiredOutputType(previousType)) return false
    if (state.usbExclusiveEnabled && isUsbOutputType(previousType)) return false
    if (!state.playbackActiveForNoisyRoute()) return false
    return nextType == null || nextType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
}

internal fun preferredOutputDevice(
    devices: Array<AudioDeviceInfo>,
    usbEnabled: Boolean,
    routed: List<AudioDeviceInfo>? = null
): AudioDeviceInfo? {
    if (usbEnabled) devices.firstOrNull { isUsbOutputType(it.mediaDeviceType) }?.let { return it }
    // 音轨报告了无法识别的设备时，连接列表不能证明耳机正在出声
    if (routed != null) return routedMediaOutput(routed)
    // 通话用的 SCO 可能先于 A2DP 出现，不能据此认定音乐已经回到耳机
    return devices.firstOrNull { isBluetoothMediaOutput(it.mediaDeviceType) }
        ?: devices.firstOrNull { isWiredOutputType(it.mediaDeviceType) }
}

private fun routedMediaOutput(routed: List<AudioDeviceInfo>): AudioDeviceInfo? {
    // 多路同时出声时，内置扬声器仍有可能外放
    if (routed.any { AudioOutputRoute.fromDeviceType(it.mediaDeviceType) == AudioOutputRoute.SPEAKER }) return null
    return routed.firstOrNull { isWiredOutputType(it.mediaDeviceType) }
        ?: routed.firstOrNull { isBluetoothMediaOutput(it.mediaDeviceType) }
        ?: routed.firstOrNull { isExternalMediaOutput(it.mediaDeviceType) }
}

private fun isBluetoothMediaOutput(type: Int): Boolean =
    type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO && isBluetoothOutputType(type)

private fun isExternalMediaOutput(type: Int): Boolean = when (AudioOutputRoute.fromDeviceType(type)) {
    AudioOutputRoute.WIRED, AudioOutputRoute.HDMI -> true
    AudioOutputRoute.OTHER -> type != AudioDeviceInfo.TYPE_FM
    else -> false
}

internal fun treatsAsUsbRouteJitter(
    state: AudioDeviceRouteSnapshot,
    previous: AudioDevice?,
    next: AudioDevice?
): Boolean {
    if (!state.usbExclusiveEnabled) return false
    val previousUsb = previous.isUsbDevice()
    val nextUsb = next.isUsbDevice()
    if (previousUsb && nextUsb) return previous.usbIdentity() != next.usbIdentity()
    return previousUsb != nextUsb
}

private fun AudioDevice?.usbIdentity(): Pair<Int, String>? = this?.let { it.type to it.name }

private fun AudioDevice?.isUsbDevice(): Boolean = this?.type?.let(::isUsbOutputType) == true

internal fun shouldIgnoreUsbSystemNoisyRoute(state: AudioDeviceRouteSnapshot, deviceType: Int?): Boolean =
    state.usbExclusiveEnabled && deviceType?.let(::isUsbOutputType) == true

internal fun AudioDeviceRouteSnapshot.canResumeInterruptedUsb(nextType: Int): Boolean =
    usbExclusiveEnabled && !allowMixedPlayback && interruptedUsbPlayback && resumeRequested && isUsbOutputType(nextType)

internal fun AudioDeviceRouteSnapshot.playbackActiveForNoisyRoute(): Boolean =
    isPlaying || playWhenReady || resumeRequested

internal fun AudioDeviceRouteSnapshot.nativeOwnsUsbRoute(native: UsbExclusiveNativeState): Boolean =
    usbExclusiveEnabled && native.ownsPlayerOutput()

internal fun UsbExclusiveNativeState.ownsPlayerOutput(): Boolean =
    transitioning || (opened && source == "player_pcm")

internal fun shouldReconfigureUsbPolicy(state: AudioDeviceRouteSnapshot, routeChanged: Boolean): Boolean =
    state.usbExclusiveEnabled && routeChanged

internal fun pausesForBluetoothDisconnect(
    state: AudioDeviceRouteSnapshot,
    previousType: Int?,
    nextType: Int?
): Boolean {
    if (!state.stopOnBluetoothDisconnect || !state.playbackActiveForNoisyRoute()) return false
    if (previousType == null || !requiresDisconnectConfirmation(previousType)) return false
    return nextType == null || nextType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
}

/**
 * 还没出声时断开耳机，播放器没有可暂停的，但等着加载的点播要作废，条件和正在放歌时会暂停的一样
 *
 * 蓝牙没有声音要保住，不用等着确认是不是一闪
 */
internal fun dropsWaitingPlaybackOnDisconnect(
    state: AudioDeviceRouteSnapshot,
    previousType: Int?,
    nextType: Int?
): Boolean {
    if (state.playbackActiveForNoisyRoute()) return false
    val playing = state.copy(isPlaying = true)
    return pausesForImmediateOutputDisconnect(playing, previousType, nextType) ||
        pausesForBluetoothDisconnect(playing, previousType, nextType)
}
