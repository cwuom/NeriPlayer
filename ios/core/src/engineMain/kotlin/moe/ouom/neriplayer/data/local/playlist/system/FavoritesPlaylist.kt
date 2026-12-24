package moe.ouom.neriplayer.data.local.playlist.system

import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

/** 安卓那份还管着各种语言的歌单名和合并，这边由曲库做，只剩下按编号找 */
object FavoritesPlaylist {
    const val SYSTEM_ID = -1001L

    internal fun firstOrNull(playlists: List<LocalPlaylist>): LocalPlaylist? = playlists.firstOrNull { it.id == SYSTEM_ID }
}
