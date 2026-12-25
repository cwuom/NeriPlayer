@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan

import androidx.media3.common.Format
import moe.ouom.neriplayer.core.player.engine.ape.ApeExtractor
import moe.ouom.neriplayer.core.player.url.buildListenTogetherFallbackAudioInfo
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.isModSong
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.deriveCodecLabel

/** Source is authoritative room metadata; quality comes from the selected host candidate. */
internal fun lanAudioSource(channelId: String): PlaybackAudioSource = when (channelId) {
    "local" -> PlaybackAudioSource.LOCAL
    "netease" -> PlaybackAudioSource.NETEASE
    "bilibili" -> PlaybackAudioSource.BILIBILI
    "youtubeMusic" -> PlaybackAudioSource.YOUTUBE_MUSIC
    "subsonic" -> PlaybackAudioSource.SUBSONIC
    else -> error("SOURCE")
}

/** 模组的歌在房间里借服务器歌曲的身份，自己这边仍然显示原来的来源 */
internal fun lanAudioSource(track: ListenTogetherTrack, song: SongItem?): PlaybackAudioSource =
    if (song?.isModSong() == true) PlaybackAudioSource.MOD else lanAudioSource(track.channelId)

internal fun lanStreamingAudioMetadata(
    channelId: String, qualityKey: String?, format: Format, localized: (Int) -> String,
): PlaybackAudioInfo {
    val source = lanAudioSource(channelId)
    val base = qualityKey?.let { buildListenTogetherFallbackAudioInfo(source, it, localized) }
        ?: PlaybackAudioInfo(source)
    // APE 读文件时就解成了 PCM，要看文件本身的格式
    val mimeType = format.containerMimeType.takeIf { it == ApeExtractor.MIME_TYPE } ?: format.sampleMimeType
    return base.copy(
        qualityOptions = emptyList(),
        codecLabel = deriveCodecLabel(mimeType),
        mimeType = mimeType,
        bitrateKbps = format.bitrate.takeIf { it > 0 }?.div(1_000),
        sampleRateHz = format.sampleRate.takeIf { it > 0 },
        channelCount = format.channelCount.takeIf { it > 0 },
    )
}
