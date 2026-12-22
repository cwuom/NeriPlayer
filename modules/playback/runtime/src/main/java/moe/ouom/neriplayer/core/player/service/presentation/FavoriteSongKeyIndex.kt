package moe.ouom.neriplayer.core.player.service.presentation

import moe.ouom.neriplayer.common.collections.IdentityMemo
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem

/**
 * 收藏歌曲的键集合
 *
 * 任何歌单变化都会触发一次刷新，收藏几千首时点一次喜欢也只算新加的那一首
 */
internal class FavoriteSongKeyIndex(keysOf: (SongItem) -> List<String> = ::favoriteKeysOf) {
    private val memo = IdentityMemo(keysOf)
    private var source: List<List<String>> = emptyList()
    private var keys: Set<String> = emptySet()

    @Synchronized
    fun update(songs: List<SongItem>): Set<String> {
        val current = memo.mapEach(songs)
        if (current !== source) {
            source = current
            keys = current.flatMapTo(HashSet(current.size * 2)) { it }
        }
        return keys
    }
}

private fun favoriteKeysOf(song: SongItem): List<String> {
    val key = song.stableKey()
    val remoteKey = FavoritesPlaylist.toSyncableSongOrNull(song)?.stableKey()
    return if (remoteKey == null || remoteKey == key) listOf(key) else listOf(key, remoteKey)
}
