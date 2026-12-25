package moe.ouom.neriplayer.core.player.download.runtime

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.player.download.AUDIO_DOWNLOAD_TAG
import moe.ouom.neriplayer.core.player.download.ResolvedDownloadSource
import moe.ouom.neriplayer.core.player.download.source.AudioDownloadSourceResolver
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SongUrlResult

/** 网易云不给完整音源时，存下播放会换到的那个 B 站视频的声音 */
internal suspend fun resolveNeteaseReplacement(
    song: SongItem,
    biliQuality: String,
    find: suspend (SongItem, String) -> SongUrlResult.Success? = DownloadHosts.sources::replaceNeteaseSong
): ResolvedDownloadSource? {
    val found = find(song, biliQuality) ?: return null
    if (!isWholeSong(song.durationMs, found.durationMs) || found.mimeType?.startsWith("video/") == true) {
        NPLogger.w(
            AUDIO_DOWNLOAD_TAG,
            "B 站替代音源不适合存成这首歌: songId=${song.id}, source=${found.cacheKeyOverride}, " +
                "songMs=${song.durationMs}, sourceMs=${found.durationMs}, mime=${found.mimeType}"
        )
        return null
    }
    NPLogger.w(AUDIO_DOWNLOAD_TAG, "网易云不给完整音源，改用 B 站音源下载: songId=${song.id}, source=${found.cacheKeyOverride}")
    return ResolvedDownloadSource(
        url = found.url,
        mimeType = found.mimeType,
        fileExtensionHint = found.mimeType?.let(AudioDownloadSourceResolver::mimeToExt),
        durationMs = found.durationMs,
        candidateUrls = found.playbackUrls() - found.url,
        contentId = found.cacheKeyOverride,
        fromBili = true
    )
}

/** 存下来的文件会一直留着，比播放严一些：时长不到一半的是片段，超过两倍的是合集。没有时长时听匹配结果的 */
private fun isWholeSong(songMs: Long, sourceMs: Long?): Boolean =
    songMs <= 0L || sourceMs == null || sourceMs * 2 > songMs && sourceMs < songMs * 2
