package moe.ouom.neriplayer.data.model.server

import moe.ouom.neriplayer.data.model.SongItem

/**
 * 服务器上保存的网络电台，播放时才向服务器取地址
 *
 * 电台不在曲库里，[ServerSongRef.from] 认不出它，所以收藏同步、评分、分享、下载和播放记录都不会拿它去请求服务器
 */
data class ServerRadioRef(val profileId: String, val stationId: String) {
    private val encodedId: String get() = ServerSongRef.encode(stationId)
    val audioId: String get() = "radio:$profileId:$encodedId"
    val cacheKey: String get() = "subsonic:$audioId"

    fun toSong(name: String, site: String, coverUrl: String?): SongItem = SongItem(
        id = ServerSongRef.surrogateId(audioId), name = name, artist = site, album = "", albumId = 0L, durationMs = 0L,
        coverUrl = coverUrl, mediaUri = "$SERVER_MEDIA_PREFIX$profileId/$RADIO_PATH/$encodedId",
        channelId = ServerSongRef.CHANNEL, audioId = audioId
    )

    companion object {
        private const val RADIO_PATH = "radio"

        fun isMediaUri(raw: String?): Boolean = raw?.startsWith(SERVER_MEDIA_PREFIX) == true && raw.contains("/$RADIO_PATH/")

        fun from(song: SongItem): ServerRadioRef? {
            val parts = song.mediaUri?.takeIf { it.startsWith(SERVER_MEDIA_PREFIX) }
                ?.removePrefix(SERVER_MEDIA_PREFIX)?.split('/') ?: return null
            if (parts.size != 3 || parts[1] != RADIO_PATH) return null
            return try { ServerSongRef.reference(parts[0], parts[2]).let { ServerRadioRef(it.profileId, it.songId) } }
            catch (_: IllegalArgumentException) { null }
        }
    }
}

fun SongItem.isServerRadio(): Boolean = ServerRadioRef.isMediaUri(mediaUri)

/** 播放器给直播报告的时长和位置只是缓冲窗口，对电台都当作 0，重新开始时才会接到正在播的地方 */
fun SongItem?.fixedTimeMs(timeMs: Long): Long = if (this?.isServerRadio() == true) 0L else timeMs
