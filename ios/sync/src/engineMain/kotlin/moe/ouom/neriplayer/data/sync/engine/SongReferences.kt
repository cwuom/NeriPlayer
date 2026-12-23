package moe.ouom.neriplayer.data.sync.engine

import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubeMusicMediaUri
import moe.ouom.neriplayer.platform.youtube.api.transport.extractYouTubeMusicVideoId
import moe.ouom.neriplayer.platform.youtube.api.transport.stableYouTubeMusicId

/** 自建服务器的歌在同步数据里的写法，来回都用安卓的 [ServerSongRef] */
object ServerSongs {
    fun reference(profileId: String, songId: String): ServerSongRef? =
        runCatching { ServerSongRef.reference(profileId, ServerSongRef.encode(songId)) }.getOrNull()

    /** 返回服务器编号和歌曲编号 */
    fun find(mediaUri: String?, audioId: String?): Pair<String, String>? =
        (ServerSongRef.fromMediaUri(mediaUri) ?: ServerSongRef.fromAudioId(audioId))?.let { it.profileId to it.songId }

    fun coverUrl(profileId: String, coverId: String): String? = reference(profileId, coverId)?.resourceUrl("cover")

    fun findCover(url: String): Pair<String, String>? {
        val parts = url.removePrefix(COVER_PREFIX).takeIf { it != url }?.split('/') ?: return null
        if (parts.size != 3 || parts[1] != "cover") return null
        return runCatching { ServerSongRef.reference(parts[0], parts[2]) }.getOrNull()?.let { it.profileId to it.songId }
    }

    private const val COVER_PREFIX = "https://${ServerSongRef.RESOURCE_HOST}/v1/"
}

object YouTubeSongs {
    fun numericId(videoId: String): Long = stableYouTubeMusicId(videoId)
    fun mediaUri(videoId: String): String = buildYouTubeMusicMediaUri(videoId)
    fun videoId(mediaUri: String?, audioId: String?): String? =
        extractYouTubeMusicVideoId(mediaUri) ?: audioId?.trim()?.takeIf { it.isNotEmpty() }
}
