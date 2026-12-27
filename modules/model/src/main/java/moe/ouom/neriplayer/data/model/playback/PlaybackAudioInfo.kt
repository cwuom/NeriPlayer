package moe.ouom.neriplayer.data.model.playback

import java.util.Locale
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit

enum class PlaybackAudioSource {
    LOCAL,
    NETEASE,
    BILIBILI,
    YOUTUBE_MUSIC,
    SUBSONIC,
    MOD;

    /** 音质由文件或来源自己决定，应用里的音质偏好对它不起作用 */
    val hasFixedQuality: Boolean get() = this == LOCAL || this == SUBSONIC
}

data class PlaybackQualityOption(
    val key: String,
    val label: String,
    val detail: String? = null
)

data class PlaybackAudioInfo(
    val source: PlaybackAudioSource,
    val isNeteaseLocalFallback: Boolean = false,
    val qualityKey: String? = null,
    val qualityLabel: String? = null,
    val qualityOptions: List<PlaybackQualityOption> = emptyList(),
    val codecLabel: String? = null,
    val mimeType: String? = null,
    val bitrateKbps: Int? = null,
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val channelCount: Int? = null,
    /** 模组音源的名字；内置平台不需要 */
    val sourceName: String? = null,
    /** 放的只是一段试听时才有 */
    val limit: PlaybackLimit? = null
) {
    val specParts: List<String>
        get() = buildPlaybackSpecParts(
            sampleRateHz = sampleRateHz,
            bitDepth = bitDepth,
            bitrateKbps = bitrateKbps
        )

    val specLabel: String?
        get() = specParts.takeIf { it.isNotEmpty() }?.joinToString(separator = " · ")
}

fun buildPlaybackSpecLabel(
    sampleRateHz: Int?,
    bitDepth: Int?,
    bitrateKbps: Int?
): String? = buildPlaybackSpecParts(sampleRateHz, bitDepth, bitrateKbps)
    .takeIf { it.isNotEmpty() }
    ?.joinToString(separator = " · ")

fun buildPlaybackSpecParts(
    sampleRateHz: Int?,
    bitDepth: Int?,
    bitrateKbps: Int?
): List<String> = listOfNotNull(
    bitDepth?.takeIf { it > 0 }?.let { "$it bit" },
    sampleRateHz?.takeIf { it > 0 }?.let(::formatPlaybackSampleRate),
    bitrateKbps?.takeIf { it > 0 }?.let { "$it kbps" }
)

fun formatPlaybackSampleRate(sampleRateHz: Int): String {
    if (sampleRateHz <= 0) return "0 Hz"
    if (sampleRateHz < 1000) return "$sampleRateHz Hz"
    val sampleRateKhz = sampleRateHz / 1000.0
    return if (sampleRateHz % 1000 == 0) {
        String.format(Locale.US, "%.0f kHz", sampleRateKhz)
    } else {
        String.format(Locale.US, "%.1f kHz", sampleRateKhz)
    }
}

fun deriveCodecLabel(mimeType: String?): String? {
    val normalizedMimeType = mimeType
        ?.substringBefore(';')
        ?.trim()
        ?.lowercase(Locale.US)
        ?.takeIf { it.isNotBlank() }
        ?: return null

    return when (normalizedMimeType) {
        "audio/flac" -> "FLAC"
        "audio/eac3",
        "audio/e-ac-3" -> "E-AC-3"
        "audio/mp4",
        "audio/m4a",
        "audio/mp4a-latm",
        "audio/aac" -> "AAC"
        "audio/wav",
        "audio/x-wav",
        "audio/vnd.wave" -> "WAV"
        "audio/mpeg",
        "audio/mp3" -> "MP3"
        "audio/webm" -> "OPUS"
        "audio/ape",
        "audio/x-ape",
        "audio/x-monkeys-audio" -> "APE"
        "application/vnd.apple.mpegurl",
        "application/x-mpegurl",
        "audio/mpegurl" -> "HLS"
        else -> normalizedMimeType.substringAfter('/', missingDelimiterValue = normalizedMimeType)
            .ifBlank { normalizedMimeType }
            .uppercase(Locale.US)
    }
}

fun estimateBitrateKbps(
    contentLength: Long?,
    durationMs: Long?
): Int? {
    if (contentLength == null || contentLength <= 0L) return null
    if (durationMs == null || durationMs <= 0L) return null
    return ((contentLength * 8L) / durationMs)
        .toInt()
        .takeIf { it > 0 }
}

data class PreferredQualityKeys(
    val netease: String = "exhigh",
    val youtube: String = "high",
    val bili: String = "high"
)

fun PreferredQualityKeys.forSource(source: PlaybackAudioSource): String? {
    return when (source) {
        PlaybackAudioSource.NETEASE -> netease
        PlaybackAudioSource.YOUTUBE_MUSIC -> youtube
        PlaybackAudioSource.BILIBILI -> bili
        PlaybackAudioSource.LOCAL, PlaybackAudioSource.SUBSONIC, PlaybackAudioSource.MOD -> null
    }
}
