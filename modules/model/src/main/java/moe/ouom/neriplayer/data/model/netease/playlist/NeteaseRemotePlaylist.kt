package moe.ouom.neriplayer.data.model.netease.playlist

data class NeteaseRemotePlaylist(
    val id: Long,
    val name: String,
    val trackCount: Int,
    val coverUrl: String? = null,
    /** 网易云自己的“我喜欢的音乐” */
    val liked: Boolean = false
)
