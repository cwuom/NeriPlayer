@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.usb.sink

import android.media.AudioDeviceInfo
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioSink
import kotlin.math.abs
import moe.ouom.neriplayer.core.player.usb.path.UsbExclusiveAudioPathTracker

/** 兼容性设置需要读写的 sink 状态 */
internal interface UsbExclusiveSinkCompatibilityPort {
    /** 原生 USB 输出正在接管 PCM */
    val nativeActive: Boolean

    /** 用户开着 USB 独占 */
    val exclusiveEnabled: Boolean

    fun pauseNativeTransport()

    fun scheduleReconfiguration(reason: String)
}

/**
 * Media3 下发给 sink 的播放设置：变速、跳过静音、音效和隧道播放都要系统 AudioTrack 处理，
 * 原生输出期间缓存这些值，交还系统输出时一次性补发
 */
internal class UsbExclusiveSinkCompatibilityOwner(
    private val fallbackSink: AudioSink,
    private val port: UsbExclusiveSinkCompatibilityPort,
) {
    var playbackParameters: PlaybackParameters = PlaybackParameters.DEFAULT
        private set
    var skipSilenceEnabled = false
        private set
    var audioAttributes: AudioAttributes? = fallbackSink.audioAttributes
        private set
    private var audioSessionId: Int? = null
    private var auxEffectInfo = NO_AUX_EFFECT
    private var preferredDevice: AudioDeviceInfo? = null
    private var preferredDeviceWasSet = false

    /** DAC 放不了这首歌的格式、改由系统播放时，指定系统仍从这台 DAC 出声。系统当前的输出可能是扬声器或蓝牙 */
    var systemUsbOutput: AudioDeviceInfo? = null
        set(value) {
            preferredDeviceWasSet = preferredDeviceWasSet || value != field
            field = value
        }
    private var outputStreamOffsetUs = 0L
    private var outputStreamOffsetWasSet = false
    private var tunnelingEnabled = false

    /** 独占原生输出时，Media3 发来的设置不能生效，只记录默认值 */
    private val nativeOwnsOutput: Boolean get() = port.nativeActive && port.exclusiveEnabled

    fun setPlaybackParameters(parameters: PlaybackParameters) {
        if (nativeOwnsOutput) {
            playbackParameters = PlaybackParameters.DEFAULT
            UsbExclusiveAudioPathTracker.updatePlaybackParameters(speed = 1f, pitch = 1f)
            return
        }
        val compatibilityChanged = playbackParameters.isDefault() != parameters.isDefault()
        playbackParameters = parameters
        UsbExclusiveAudioPathTracker.updatePlaybackParameters(speed = parameters.speed, pitch = parameters.pitch)
        if (!port.nativeActive) {
            fallbackSink.setPlaybackParameters(parameters)
        } else if (!parameters.isDefault()) {
            port.pauseNativeTransport()
        }
        scheduleReconfigurationIf(compatibilityChanged, "audio_sink_playback_parameters_changed")
    }

    fun setSkipSilenceEnabled(enabled: Boolean) {
        if (nativeOwnsOutput) {
            skipSilenceEnabled = false
            UsbExclusiveAudioPathTracker.updateSkipSilence(false)
            return
        }
        val compatibilityChanged = skipSilenceEnabled != enabled
        skipSilenceEnabled = enabled
        UsbExclusiveAudioPathTracker.updateSkipSilence(enabled)
        if (!port.nativeActive) {
            fallbackSink.setSkipSilenceEnabled(enabled)
        } else if (enabled) {
            port.pauseNativeTransport()
        }
        scheduleReconfigurationIf(compatibilityChanged, "skip_silence_compatibility_changed")
    }

    fun setAudioAttributes(attributes: AudioAttributes) {
        audioAttributes = attributes
        if (!port.nativeActive) fallbackSink.setAudioAttributes(attributes)
    }

    fun setAudioSessionId(sessionId: Int) {
        audioSessionId = sessionId
        if (!port.nativeActive) fallbackSink.setAudioSessionId(sessionId)
    }

    fun setAuxEffectInfo(info: AuxEffectInfo) {
        if (nativeOwnsOutput) {
            auxEffectInfo = NO_AUX_EFFECT
            return
        }
        val compatibilityChanged = auxEffectInfo.hasEffect() != info.hasEffect()
        auxEffectInfo = info
        if (!port.nativeActive) {
            fallbackSink.setAuxEffectInfo(info)
        } else if (info.hasEffect()) {
            port.pauseNativeTransport()
        }
        scheduleReconfigurationIf(compatibilityChanged, "aux_effect_compatibility_changed")
    }

    /** 原生输出期间只记录，清空设备的含义由 sink 判断 */
    fun setPreferredDevice(device: AudioDeviceInfo?) {
        preferredDevice = device
        preferredDeviceWasSet = true
        if (!port.nativeActive) fallbackSink.setPreferredDevice(device ?: systemUsbOutput)
    }

    fun setOutputStreamOffsetUs(offsetUs: Long) {
        outputStreamOffsetUs = offsetUs
        outputStreamOffsetWasSet = true
        if (!port.nativeActive) fallbackSink.setOutputStreamOffsetUs(offsetUs)
    }

    fun enableTunneling() {
        if (nativeOwnsOutput) {
            tunnelingEnabled = false
            return
        }
        val compatibilityChanged = !tunnelingEnabled
        tunnelingEnabled = true
        if (!port.nativeActive) fallbackSink.enableTunnelingV21() else port.pauseNativeTransport()
        scheduleReconfigurationIf(compatibilityChanged, "tunneling_enabled")
    }

    fun disableTunneling() {
        val compatibilityChanged = tunnelingEnabled
        tunnelingEnabled = false
        if (!port.nativeActive) fallbackSink.disableTunneling()
        scheduleReconfigurationIf(compatibilityChanged, "tunneling_disabled")
    }

    /** 当前设置要求系统处理 PCM 的原因；null 表示这些设置不妨碍原生输出 */
    fun nativeBlockReason(): String? = when {
        !playbackParameters.isDefault() -> "playback_parameters_require_system_processor"
        skipSilenceEnabled -> "skip_silence_requires_system_processor"
        tunnelingEnabled -> "tunneling_requires_system_audio_track"
        auxEffectInfo.hasEffect() -> "aux_effect_requires_system_audio_track"
        else -> null
    }

    /** 切回系统输出时补发原生期间缓存的设置，系统 AudioTrack 才能按 Media3 的要求工作 */
    fun applyToFallback(volume: Float) {
        audioAttributes?.let(fallbackSink::setAudioAttributes)
        audioSessionId?.let(fallbackSink::setAudioSessionId)
        fallbackSink.setAuxEffectInfo(auxEffectInfo)
        fallbackSink.setPlaybackParameters(playbackParameters)
        fallbackSink.setSkipSilenceEnabled(skipSilenceEnabled)
        fallbackSink.setVolume(volume)
        if (preferredDeviceWasSet) fallbackSink.setPreferredDevice(preferredDevice ?: systemUsbOutput)
        if (outputStreamOffsetWasSet) fallbackSink.setOutputStreamOffsetUs(outputStreamOffsetUs)
        if (tunnelingEnabled) fallbackSink.enableTunnelingV21() else fallbackSink.disableTunneling()
    }

    private fun scheduleReconfigurationIf(changed: Boolean, reason: String) {
        if (changed && port.exclusiveEnabled) port.scheduleReconfiguration(reason)
    }

    private companion object {
        const val PARAMETER_EPSILON = 0.0001f
        val NO_AUX_EFFECT = AuxEffectInfo(AuxEffectInfo.NO_AUX_EFFECT_ID, 0f)

        fun PlaybackParameters.isDefault(): Boolean =
            abs(speed - 1f) <= PARAMETER_EPSILON && abs(pitch - 1f) <= PARAMETER_EPSILON

        fun AuxEffectInfo.hasEffect(): Boolean = effectId != AuxEffectInfo.NO_AUX_EFFECT_ID
    }
}
