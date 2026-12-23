package moe.ouom.neriplayer.core.player.lifecycle.quality

import moe.ouom.neriplayer.core.player.url.listenTogetherQualityRank
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource

/** 在线播放缓存属于哪个平台、按哪一档音质存的 */
internal data class QualityCacheKey(val source: PlaybackAudioSource, val quality: String)

/**
 * 只认按用户所选音质命名的缓存键，格式见 PlaybackMediaItemFactory。
 * 试听片段按平台实际给的音质命名，自动换源和一起听的音频不跟着音质设置走，都返回空
 */
internal fun parseQualityCacheKey(key: String): QualityCacheKey? {
    val (source, body) = when {
        key.startsWith("netease-preview-") || key.startsWith("bili-auto-") -> return null
        key.startsWith("netease-") -> PlaybackAudioSource.NETEASE to key.removeSuffix("-fallback-v1")
        key.startsWith("bili-") -> PlaybackAudioSource.BILIBILI to key
        key.startsWith("ytmusic-") -> PlaybackAudioSource.YOUTUBE_MUSIC to key.removeSuffix("-stable-m4a")
        else -> return null
    }
    val quality = body.substringAfterLast('-')
    if (listenTogetherQualityRank(source, quality) == null) return null
    return QualityCacheKey(source, quality)
}
