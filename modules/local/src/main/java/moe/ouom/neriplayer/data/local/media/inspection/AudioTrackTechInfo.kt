package moe.ouom.neriplayer.data.local.media.inspection

internal data class AudioTrackTechInfo(
    val audioMimeType: String?,
    val bitrateKbps: Int?,
    val sampleRateHz: Int?,
    val channelCount: Int?,
    val durationMs: Long?
)
