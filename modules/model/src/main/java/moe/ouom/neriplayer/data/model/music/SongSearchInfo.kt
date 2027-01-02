package moe.ouom.neriplayer.data.model.music

import kotlinx.serialization.Serializable

@Serializable
data class SongSearchInfo(
    val id: String,
    val songName: String,
    val singer: String,
    val duration: String,
    val source: MusicPlatform,
    val albumName: String?,
    val coverUrl: String?,
    val qqMusicKeys: QQMusicSongKeys? = null,
    /** 平台写明的译名和别名 */
    val otherNames: List<String> = emptyList()
)

/** 一首歌在 QQ 音乐里除 mid 以外的几个编号 */
@Serializable
data class QQMusicSongKeys(val songId: Long, val mediaMid: String?, val albumMid: String?)
