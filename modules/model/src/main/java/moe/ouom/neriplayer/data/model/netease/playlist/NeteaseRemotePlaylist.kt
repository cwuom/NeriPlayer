package moe.ouom.neriplayer.data.model.netease.playlist

data class NeteaseRemotePlaylist(
    val id: Long,
    val name: String,
    val trackCount: Int,
    val coverUrl: String? = null
)
