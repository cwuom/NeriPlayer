package moe.ouom.neriplayer.data.model.playback.usb

enum class UsbHardwareVolumeStatus(val failed: Boolean) {
    FIXED(false),
    ACTIVE(false),
    RETRY(true),
    RECONNECT(true)
}

data class UsbExclusiveAudioPathState(
    val requestedPath: String = REQUESTED_SYSTEM,
    val effectivePath: String = EFFECTIVE_SYSTEM,
    val fallbackReason: String? = null,
    val inputFormat: String = "none",
    val requestedPlaybackParameters: String = "speed=1.0 pitch=1.0",
    val skipSilence: Boolean = false,
    val sinkPlaying: Boolean = false,
    val nativePaused: Boolean = false,
    val requestedVolume: Float = 1f,
    val generation: Long = 0L,
    val hardwareVolumeStatus: UsbHardwareVolumeStatus = UsbHardwareVolumeStatus.FIXED
) {
    val hardwareVolume: Boolean get() = hardwareVolumeStatus == UsbHardwareVolumeStatus.ACTIVE
    val hardwareVolumeFailed: Boolean get() = hardwareVolumeStatus.failed

    companion object {
        const val REQUESTED_SYSTEM = "SYSTEM_AUDIO"
        const val REQUESTED_NATIVE_USB = "NATIVE_USB"
        const val EFFECTIVE_SYSTEM = "SYSTEM_AUDIO"
        const val EFFECTIVE_NATIVE_USB = "NATIVE_USB"
    }
}
