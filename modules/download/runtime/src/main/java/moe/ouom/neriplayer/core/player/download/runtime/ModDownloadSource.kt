package moe.ouom.neriplayer.core.player.download.runtime

import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.player.download.ResolvedDownloadSource
import moe.ouom.neriplayer.core.player.download.source.DownloadSourceUnavailableException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableStreamType
import moe.ouom.neriplayer.data.model.extension.ModAudioProvider
import moe.ouom.neriplayer.data.model.extension.ModStream
import moe.ouom.neriplayer.data.model.extension.ModUnavailableException

internal suspend fun resolveModSong(
    song: SongItem,
    quality: String,
    mods: ModAudioProvider? = DownloadHosts.sources.modAudio
): ResolvedDownloadSource = try {
    (mods ?: throw ModUnavailableException()).resolve(song, quality).toDownloadSource()
} catch (error: ModUnavailableException) {
    // 模组不在时重试没有意义，直接告诉用户来源不可用
    throw DownloadSourceUnavailableException(error.message.orEmpty())
}

/** 和播放同一套规则：用户让模组优先时先问模组，平台给不出时再问一次 */
internal suspend fun resolvePlatformSongWithMods(
    song: SongItem,
    quality: String,
    mods: ModAudioProvider? = DownloadHosts.sources.modAudio,
    platform: suspend () -> ResolvedDownloadSource?
): ResolvedDownloadSource? {
    suspend fun replacement(unavailable: Boolean): ResolvedDownloadSource? = mods
        ?.takeIf { it.canReplace(song, unavailable) }
        ?.replace(song, quality, unavailable)
        ?.toDownloadSource()
    replacement(unavailable = false)?.let { return it }
    val refusal = try {
        platform()?.let { return it }
        null
    } catch (error: DownloadSourceUnavailableException) {
        error
    }
    replacement(unavailable = true)?.let { return it }
    refusal?.let { throw it }
    return null
}

/** 有整个文件的地址就不用播放列表；只有播放列表时按分片下载，和 YouTube 的分片走同一条路 */
private fun ModStream.toDownloadSource(): ResolvedDownloadSource {
    val all = listOf(url) + candidateUrls
    val files = all - playlistUrls
    if (files.isEmpty()) {
        return ResolvedDownloadSource(
            url = url, mimeType = "audio/aac", fileExtensionHint = "aac", streamType = YouTubePlayableStreamType.HLS,
            durationMs = durationMs, candidateUrls = candidateUrls
        )
    }
    return ResolvedDownloadSource(url = files.first(), mimeType = mimeType, durationMs = durationMs, candidateUrls = files.drop(1))
}
