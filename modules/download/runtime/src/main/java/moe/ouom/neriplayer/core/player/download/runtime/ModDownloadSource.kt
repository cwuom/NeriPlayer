package moe.ouom.neriplayer.core.player.download.runtime

import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.player.download.ResolvedDownloadSource
import moe.ouom.neriplayer.core.player.download.source.DownloadSourceUnavailableException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadFailureReason
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableStreamType
import moe.ouom.neriplayer.data.model.extension.ModAudioProvider
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.data.model.extension.ModRejectedUrl
import moe.ouom.neriplayer.data.model.extension.ModSongRefusedException
import moe.ouom.neriplayer.data.model.extension.ModStream
import moe.ouom.neriplayer.data.model.extension.ModUnavailableException
import moe.ouom.neriplayer.data.model.extension.ModUrlReason
import moe.ouom.neriplayer.data.model.extension.ModUrlRequest

/** [use] 说明用户在哪里给模组选的音质，没有单独选过时用 [quality]。[chosen] 是下载前挑好的那一档，有就只听它的 */
internal suspend fun resolveModSong(
    song: SongItem,
    quality: String,
    use: ModQualityUse = ModQualityUse.Download,
    rejected: ModRejectedUrl? = null,
    mods: ModAudioProvider? = DownloadHosts.sources.modAudio,
    chosen: String? = null
): ResolvedDownloadSource = try {
    val provider = mods ?: throw ModUnavailableException()
    val level = chosen ?: provider.qualityFor(song, quality, use)
    provider.resolve(song, level, ModUrlRequest(ModUrlReason.Download, rejected)).toDownloadSource()
} catch (error: ModUnavailableException) {
    // 模组不在时重试没有意义，直接告诉用户来源不可用
    throw DownloadSourceUnavailableException(error.message.orEmpty())
} catch (error: ModSongRefusedException) {
    throw DownloadSourceUnavailableException(error.message.orEmpty(), userMessage = error.userMessage)
}

/** 和播放同一套规则：用户让模组优先时先问模组，平台给不出时再问一次；平台明确拒绝、模组也没有时才用 [alternate] */
internal suspend fun resolvePlatformSongWithMods(
    song: SongItem,
    quality: String,
    mods: ModAudioProvider? = DownloadHosts.sources.modAudio,
    alternate: suspend () -> ResolvedDownloadSource? = { null },
    platform: suspend () -> ResolvedDownloadSource?
): ResolvedDownloadSource? {
    suspend fun replacement(unavailable: Boolean): ResolvedDownloadSource? = mods
        ?.takeIf { it.canReplace(song, unavailable) }
        ?.replace(song, quality, unavailable)
        ?.takeIf { it.preview == null }
        ?.toDownloadSource()
    replacement(unavailable = false)?.let { return it }
    val refusal = try {
        platform()?.let { return it }
        null
    } catch (error: DownloadSourceUnavailableException) {
        error
    }
    replacement(unavailable = true)?.let { return it }
    if (refusal == null) return null
    return alternate() ?: throw refusal
}

/** 有整个文件的地址就不用播放列表；只有播放列表时按分片下载，和 YouTube 的分片走同一条路 */
private fun ModStream.toDownloadSource(): ResolvedDownloadSource {
    if (preview != null) {
        throw DownloadSourceUnavailableException("mod source only has a preview", DownloadFailureReason.PREVIEW_ONLY, userMessage = notice)
    }
    val all = listOf(url) + candidateUrls
    val files = all - playlistUrls
    if (files.isEmpty()) {
        return ResolvedDownloadSource(
            url = url, mimeType = "audio/aac", fileExtensionHint = "aac", streamType = YouTubePlayableStreamType.HLS,
            durationMs = durationMs, candidateUrls = candidateUrls
        )
    }
    return ResolvedDownloadSource(
        url = files.first(), mimeType = mimeType, durationMs = durationMs, candidateUrls = files.drop(1),
        contentLength = file.size, contentMd5 = file.md5, contentId = (file.id ?: file.md5)?.let { "mod:$origin:$it" }
    )
}
