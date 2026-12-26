package moe.ouom.neriplayer.data.sync.change

import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncFavoritePlaylist
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.sync.identity.identity

internal object SyncPlaylistChangeDetector {
    fun playlistsChanged(remote: SyncData, merged: SyncData): Boolean {
        // 已删歌单没有显示顺序，旧版本会按自己的顺序存，比较它们的先后会让新旧设备轮流上传
        if (activeIds(remote) != activeIds(merged) || remote.playlists.size != merged.playlists.size) return true
        val remoteMap = remote.playlists.associateBy(SyncPlaylist::id)
        return merged.playlists.any { playlist ->
            val previous = remoteMap[playlist.id] ?: return@any true
            !samePlaylist(previous, playlist)
        }
    }

    private fun activeIds(data: SyncData): List<Long> = data.playlists.filterNot(SyncPlaylist::isDeleted).map(SyncPlaylist::id)

    fun favoritesChanged(remote: SyncData, merged: SyncData): Boolean {
        if (remote.favoritePlaylists.size != merged.favoritePlaylists.size) return true
        return SyncCollectionComparison.keyedChanged(
            remote.favoritePlaylists, merged.favoritePlaylists, { "${it.id}_${it.source}" }, ::sameFavorite
        )
    }

    private fun samePlaylist(a: SyncPlaylist, b: SyncPlaylist): Boolean =
        a.isDeleted == b.isDeleted && a.name == b.name && a.songOrderVersion == b.songOrderVersion &&
            sameDeletionTime(a, b) && sameSongs(a.songs, b.songs)

    // 删除时间决定歌单能否被别的设备带回来，远端留着旧时间，更早的编辑就会让已删的歌单重新出现
    private fun sameDeletionTime(a: SyncPlaylist, b: SyncPlaylist): Boolean = !a.isDeleted || a.modifiedAt == b.modifiedAt

    private fun sameFavorite(a: SyncFavoritePlaylist, b: SyncFavoritePlaylist): Boolean =
        a.isDeleted == b.isDeleted && a.modifiedAt == b.modifiedAt && a.sortOrder == b.sortOrder &&
            a.trackCount == b.trackCount && sameSongs(a.songs, b.songs)

    private fun sameSongs(a: List<SyncSong>, b: List<SyncSong>): Boolean =
        !SyncCollectionComparison.orderedChanged(a, b) { first, second ->
            first.identity() == second.identity() && SyncSongMetadataComparison.same(first, second)
        }
}
