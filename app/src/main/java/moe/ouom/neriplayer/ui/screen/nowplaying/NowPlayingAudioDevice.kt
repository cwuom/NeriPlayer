package moe.ouom.neriplayer.ui.screen.nowplaying

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.SpeakerGroup
import androidx.compose.material.icons.outlined.CastConnected
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.effects.resolveAudioOutputForDisplay
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaCastState
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsOutput
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute

internal class NowPlayingAudioDeviceOwner(private val audioManager: AudioManager) {
    var devices by mutableStateOf(audioManager.connectedOutputs())
        private set

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refresh()
    }

    private fun refresh() {
        devices = audioManager.connectedOutputs()
    }

    fun register() {
        audioManager.registerAudioDeviceCallback(callback, null)
    }

    fun unregister() {
        audioManager.unregisterAudioDeviceCallback(callback)
    }
}

internal data class NowPlayingAudioOutput(
    val device: Pair<String, ImageVector>,
    val isCastingActive: Boolean
)

internal val LocalNowPlayingAudioDevice = compositionLocalOf<NowPlayingAudioOutput?> { null }

@Composable
fun rememberAudioDeviceInfo(): Pair<String, ImageVector> = rememberNowPlayingAudioOutput().device

@Composable
internal fun rememberNowPlayingAudioOutput(): NowPlayingAudioOutput {
    LocalNowPlayingAudioDevice.current?.let { return it }
    val context = LocalContext.current
    val audioManager = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val owner = remember(audioManager) { NowPlayingAudioDeviceOwner(audioManager) }
    val castState = moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager.castStateFlow
        .collectAsStateWithLifecycle()
    DisposableEffect(owner) {
        owner.register()
        onDispose(owner::unregister)
    }
    return rememberDisplayedAudioDeviceInfo(rememberLocalAudioDevice(context, owner.devices), castState)
}

@Composable
private fun rememberLocalAudioDevice(context: Context, devices: Array<AudioDeviceInfo>): Pair<String, ImageVector> {
    val output by PlayerManager.audioEffectsOutputFlow.collectAsStateWithLifecycle()
    // 播放器初始化前，路由流里的扬声器只是初始值
    val routed = output.takeIf { PlayerManager.isPlayerInitialized() }
    return remember(context, routed, devices) { localAudioDevice(context, routed, devices) }
}

@Composable
internal fun rememberDisplayedAudioDeviceInfo(
    localDeviceInfo: Pair<String, ImageVector>,
    castState: State<DlnaCastState>
): NowPlayingAudioOutput = remember(localDeviceInfo, castState) {
    // 投屏进度和音量频繁刷新，只有输出设备和连接状态才影响工具栏
    derivedStateOf {
        val cast = castState.value
        NowPlayingAudioOutput(resolveDisplayedAudioDeviceInfo(localDeviceInfo, cast), cast.isCastingActive)
    }
}.value

internal fun resolveDisplayedAudioDeviceInfo(
    localDeviceInfo: Pair<String, ImageVector>,
    castState: DlnaCastState
): Pair<String, ImageVector> {
    val activeDlnaDevice = castState.activeDevice
    if (castState.isCastingActive && activeDlnaDevice != null) {
        return Pair(activeDlnaDevice.friendlyName, Icons.Outlined.CastConnected)
    }
    return localDeviceInfo
}

fun getCurrentAudioDevice(audioManager: AudioManager, context: Context): Pair<String, ImageVector> {
    val output = PlayerManager.audioEffectsOutputFlow.value.takeIf { PlayerManager.isPlayerInitialized() }
    return localAudioDevice(context, output, audioManager.connectedOutputs())
}

private fun AudioManager.connectedOutputs(): Array<AudioDeviceInfo> = try {
    getDevices(AudioManager.GET_DEVICES_OUTPUTS)
} catch (_: SecurityException) {
    emptyArray()
}

internal fun localAudioDevice(
    context: Context,
    output: AudioEffectsOutput?,
    devices: Array<AudioDeviceInfo>
): Pair<String, ImageVector> {
    val device = resolveAudioOutputForDisplay(output, devices)
    val (fallback, icon) = when (device.route) {
        AudioOutputRoute.SPEAKER -> CoreCommonR.string.nowplaying_phone_speaker to Icons.Default.SpeakerGroup
        AudioOutputRoute.WIRED -> CoreCommonR.string.nowplaying_wired_headset to Icons.Default.Headset
        AudioOutputRoute.BLUETOOTH -> CoreCommonR.string.nowplaying_bluetooth_device to Icons.Default.Headset
        AudioOutputRoute.USB -> CoreCommonR.string.device_usb_audio to Icons.Default.Headset
        AudioOutputRoute.HDMI -> R.string.audio_effects_route_hdmi to Icons.Default.SpeakerGroup
        AudioOutputRoute.OTHER -> CoreCommonR.string.device_external_audio to Icons.Default.SpeakerGroup
    }
    return (device.displayName ?: context.getString(fallback)) to icon
}
