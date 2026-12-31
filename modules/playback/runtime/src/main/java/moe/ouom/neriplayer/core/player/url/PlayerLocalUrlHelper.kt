package moe.ouom.neriplayer.core.player.url

import android.content.Context
import android.net.Uri
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.deriveCodecLabel
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.local.media.localMediaReadUri

internal fun buildLocalPlaybackAudioInfo(song: SongItem, context: Context): PlaybackAudioInfo? {
    val localUri = song.localMediaReadUri(context) ?: return null
    return buildLocalPlaybackAudioInfo(localUri, context)
}

internal fun buildLocalPlaybackAudioInfo(localUri: Uri, context: Context): PlaybackAudioInfo? {
    return runCatching {
        LocalMediaSupport.inspectQuick(
            context = context,
            uri = localUri,
            includeAudioTrackInfo = true
        )
    }.getOrNull()?.let { details ->
        PlaybackAudioInfo(
            source = PlaybackAudioSource.LOCAL,
            codecLabel = localCodecLabel(details.audioMimeType, details.mimeType, details.fileExtension),
            mimeType = details.audioMimeType ?: details.mimeType,
            bitrateKbps = details.bitrateKbps,
            sampleRateHz = details.sampleRateHz,
            bitDepth = details.bitsPerSample,
            channelCount = details.channelCount
        )
    }
}

/** 系统读 FLAC 和 WAV 时只报解出来的 PCM，格式要看文件本身；文件没有类型，或者只说是一串字节，就看扩展名 */
internal fun localCodecLabel(trackMimeType: String?, fileMimeType: String?, extension: String?): String? =
    deriveCodecLabel(trackMimeType?.takeUnless { it == "audio/raw" } ?: fileMimeType?.takeUnless { it == "application/octet-stream" })
        ?: extension?.takeIf(String::isNotBlank)?.let { deriveCodecLabel("audio/$it") }
