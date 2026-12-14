package moe.ouom.neriplayer.ui.screen.playlist

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.remoteDownloadIdentityOrNull
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.playback.SongIdentityLookup
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

internal class FavoriteSongLookup(songs: List<SongItem>) {
    private val identities = SongIdentityLookup.forSongs(songs)
    private val candidatesById = HashMap<Long, MutableList<SongItem>>()

    init {
        songs.forEach { song ->
            favoriteCandidateIds(song).forEach { id ->
                candidatesById.getOrPut(id) { mutableListOf() }.add(song)
            }
        }
    }

    fun contains(song: SongItem): Boolean {
        if (identities.contains(song)) return true
        return favoriteCandidateIds(song).any { id ->
            candidatesById[id]?.any { FavoritesPlaylist.matchesSong(it, song) } == true
        }
    }
}

/** 收藏歌单变化时才重建索引，换歌和逐行判断只做查询，不再逐首扫描整个收藏 */
@Composable
internal fun rememberFavoriteSongLookup(
    playlists: List<LocalPlaylist>,
    context: Context
): FavoriteSongLookup = remember(playlists, context) {
    FavoriteSongLookup(FavoritesPlaylist.firstOrNull(playlists, context)?.songs.orEmpty())
}

private fun favoriteCandidateIds(song: SongItem): Set<Long> = buildSet {
    // 候选索引只缩小搜索范围，是否收藏仍由仓库的匹配规则决定
    add(song.identity().id)
    song.remoteDownloadIdentityOrNull()?.let { add(it.id) }
    song.matchedSongId?.toLongOrNull()?.let(::add)
}
