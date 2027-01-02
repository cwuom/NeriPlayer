package moe.ouom.neriplayer.data.model.netease.collection

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.PlaylistLoadFailure

data class NeteaseCollectionHeader(
    val id: Long,
    val isAlbum: Boolean,
    val name: String,
    val coverUrl: String,
    val playCount: Long,
    val trackCount: Int,
    /** 这是哪个账号的「我喜欢的音乐」，普通歌单为 0；本机缓存里没有记，读到网易云的回复之前是 null */
    val likedSongsOf: Long? = null
)

data class NeteaseCollectionDetailUiState(
    val loading: Boolean = true,
    val error: PlaylistLoadFailure? = null,
    val header: NeteaseCollectionHeader? = null,
    val tracks: List<SongItem> = emptyList()
)
