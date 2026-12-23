package moe.ouom.neriplayer.core.player.lan.track

import moe.ouom.neriplayer.data.model.playback.SongUrlResult

/** 房间里放模组的歌时，主控可以转发的地址。成员要的是一整首歌的完整文件，试听片段和分片列表都不行 */
internal fun lanModStreamUrls(result: SongUrlResult): List<String> {
    val stream = checkNotNull(result as? SongUrlResult.Success) { "SOURCE" }
    check(!stream.isPreviewClip) { "FULL_AUDIO_REQUIRED" }
    return checkNotNull(stream.withoutPlaylists()) { "AUDIO_FORMAT" }.playbackUrls()
}
