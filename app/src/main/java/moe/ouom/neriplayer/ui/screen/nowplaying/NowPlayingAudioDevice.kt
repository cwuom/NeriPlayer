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
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaCastState

internal class NowPlayingAudioDeviceOwner(
    private val audioManager: AudioManager,
    private val context: Context
) {
    var deviceInfo by mutableStateOf(getCurrentAudioDevice(audioManager, context))
        private set

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refresh()
    }

    private fun refresh() {
        deviceInfo = getCurrentAudioDevice(audioManager, context)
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
    val owner = remember(context, audioManager) { NowPlayingAudioDeviceOwner(audioManager, context) }
    val castState = moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager.castStateFlow
        .collectAsStateWithLifecycle()
    DisposableEffect(owner) {
        owner.register()
        onDispose(owner::unregister)
    }
    return rememberDisplayedAudioDeviceInfo(owner.deviceInfo, castState)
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
    val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    val bluetooth = findBluetoothAudioDevice(devices)
    return if (bluetooth != null) bluetoothAudioOutput(bluetooth, context)
    else wiredOrSpeakerAudioOutput(devices, context)
}

private fun findBluetoothAudioDevice(devices: Array<AudioDeviceInfo>): AudioDeviceInfo? =
    devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }

private fun bluetoothAudioOutput(device: AudioDeviceInfo, context: Context): Pair<String, ImageVector> =
    Pair(readBluetoothDeviceName(device, context), Icons.Default.Headset)

private fun readBluetoothDeviceName(device: AudioDeviceInfo, context: Context): String = try {
    device.productName.toString().ifBlank { context.getString(CoreCommonR.string.nowplaying_bluetooth_device) }
} catch (_: SecurityException) {
    context.getString(CoreCommonR.string.nowplaying_bluetooth_device)
}

private fun wiredOrSpeakerAudioOutput(
    devices: Array<AudioDeviceInfo>,
    context: Context
): Pair<String, ImageVector> {
    val hasWiredHeadset = devices.any {
        it.type in setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
    }
    return if (hasWiredHeadset) {
        Pair(context.getString(CoreCommonR.string.nowplaying_wired_headset), Icons.Default.Headset)
    } else {
        Pair(context.getString(CoreCommonR.string.nowplaying_phone_speaker), Icons.Default.SpeakerGroup)
    }
}
