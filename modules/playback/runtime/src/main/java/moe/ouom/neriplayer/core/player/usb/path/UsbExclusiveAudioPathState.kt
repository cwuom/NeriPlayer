package moe.ouom.neriplayer.core.player.usb.path

import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveAudioPathState
import moe.ouom.neriplayer.data.model.playback.usb.UsbHardwareVolumeStatus

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

internal fun sameUsbExclusiveAudioPathConfiguration(
    previous: UsbExclusiveAudioPathState,
    current: UsbExclusiveAudioPathState
): Boolean {
    // 音量渐变会逐步更新诊断状态，服务保活只需响应路径和播放配置的变化
    return previous.copy(generation = current.generation, requestedVolume = current.requestedVolume) == current
}

object UsbExclusiveAudioPathTracker {
    val state: StateFlow<UsbExclusiveAudioPathState>
        field = MutableStateFlow(UsbExclusiveAudioPathState())
    @Volatile
    private var forcedSystemFallbackReason: String? = null

    fun updateRequested(enabled: Boolean) {
        forcedSystemFallbackReason = null
        state.update { current ->
            current.copy(
                requestedPath = if (enabled) {
                    UsbExclusiveAudioPathState.REQUESTED_NATIVE_USB
                } else {
                    UsbExclusiveAudioPathState.REQUESTED_SYSTEM
                },
                fallbackReason = null,
                generation = current.generation + 1L
            )
        }
    }

    fun forceSystemFallback(reason: String) {
        forcedSystemFallbackReason = reason
        state.update { current -> current.copy(fallbackReason = reason) }
    }

    fun clearForcedSystemFallback() {
        forcedSystemFallbackReason = null
        state.update { current -> current.copy(fallbackReason = null) }
    }

    fun forcedSystemFallbackReason(): String? = forcedSystemFallbackReason

    fun updateConfigured(
        usingNative: Boolean,
        fallbackReason: String?,
        inputFormat: String
    ) {
        state.update { current ->
            current.copy(
                effectivePath = if (usingNative) {
                    UsbExclusiveAudioPathState.EFFECTIVE_NATIVE_USB
                } else {
                    UsbExclusiveAudioPathState.EFFECTIVE_SYSTEM
                },
                fallbackReason = fallbackReason,
                inputFormat = inputFormat,
                nativePaused = usingNative && !current.sinkPlaying,
                hardwareVolumeStatus = if (usingNative) current.hardwareVolumeStatus else UsbHardwareVolumeStatus.FIXED,
                generation = current.generation + 1L
            )
        }
    }

    fun updatePlaybackParameters(speed: Float, pitch: Float) {
        state.update { current ->
            current.copy(requestedPlaybackParameters = "speed=$speed pitch=$pitch")
        }
    }

    fun updateSkipSilence(enabled: Boolean) {
        state.update { current -> current.copy(skipSilence = enabled) }
    }

    fun updatePlaying(playing: Boolean, usingNative: Boolean) {
        state.update { current ->
            current.copy(
                sinkPlaying = playing,
                nativePaused = usingNative && !playing
            )
        }
    }

    fun updateNativePaused(paused: Boolean, sinkPlaying: Boolean) {
        state.update { current ->
            current.copy(
                sinkPlaying = sinkPlaying,
                nativePaused = paused
            )
        }
    }

    fun updateVolume(volume: Float) {
        state.update { current -> current.copy(requestedVolume = volume) }
    }

    fun updateHardwareVolume(status: UsbHardwareVolumeStatus) {
        state.update { current -> current.copy(hardwareVolumeStatus = status) }
    }
}
