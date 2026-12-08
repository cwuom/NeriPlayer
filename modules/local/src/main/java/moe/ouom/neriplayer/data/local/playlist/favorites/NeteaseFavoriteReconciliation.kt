package moe.ouom.neriplayer.data.local.playlist.favorites

import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem

internal data class NeteaseFavoriteChanges(
    val addLocal: Set<Long>,
    val removeLocal: Set<Long>,
    val addRemote: Set<Long>,
    val removeRemote: Set<Long>
)

// 与 FavoritesPlaylist.matchesSong 使用同一身份，去重后保留的本地匹配副本仍算作该网易云曲目
internal fun localNeteaseFavoriteSongs(songs: List<SongItem>): Map<Long, List<SongItem>> =
    songs.mapNotNull { song -> FavoritesPlaylist.neteaseFavoriteSongId(song)?.let { it to song } }
        .groupBy({ it.first }, { it.second })

internal fun planNeteaseFavoriteChanges(
    local: Set<Long>,
    remote: Set<Long>,
    previouslyShared: Set<Long>
): NeteaseFavoriteChanges {
    val localOnly = local - remote
    val remoteOnly = remote - local
    // Only an ID observed on both sides can have been removed from one side.
    return NeteaseFavoriteChanges(
        addLocal = remoteOnly - previouslyShared,
        removeLocal = localOnly intersect previouslyShared,
        addRemote = localOnly - previouslyShared,
        removeRemote = remoteOnly intersect previouslyShared
    )
}
