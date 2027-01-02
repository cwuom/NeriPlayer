package moe.ouom.neriplayer.ui.screen.playlist

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.collections.IdentityMemo
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.remoteDownloadIdentityOrNull
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.playback.SongIdentityLookup
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

internal class FavoriteSongLookup private constructor(keys: Collection<FavoriteSongKeys>) {
    private val identities = SongIdentityLookup.of(keys.map { it.identity }, keys.map { it.localSourceKeys })
    private val candidatesById = HashMap<Long, MutableList<SongItem>>(keys.size * 2)

    init {
        for (entry in keys) for (id in entry.candidateIds) {
            candidatesById.getOrPut(id) { ArrayList(1) }.add(entry.song)
        }
    }

    constructor(songs: List<SongItem>) : this(songs.map(::FavoriteSongKeys))

    fun contains(song: SongItem): Boolean {
        if (identities.contains(song)) return true
        return favoriteCandidateIds(song).any { id ->
            candidatesById[id]?.any { FavoritesPlaylist.matchesSong(it, song) } == true
        }
    }

    companion object {
        private val shared = SharedIndex()

        /**
         * 首页、歌单页、播放页和播放队列常常同时开着，用的是同一份收藏，共用一份索引
         *
         * 换页面时直接取用；收藏变了也只为新加的歌重算，其余沿用
         */
        fun shared(songs: List<SongItem>): FavoriteSongLookup = shared.lookupFor(songs)
    }

    private class SharedIndex {
        private val memo = IdentityMemo(::FavoriteSongKeys)
        private var entries: List<FavoriteSongKeys> = emptyList()
        private var lookup = FavoriteSongLookup(entries)

        @Synchronized
        fun lookupFor(songs: List<SongItem>): FavoriteSongLookup {
            val current = memo.mapEach(songs)
            if (current !== entries) {
                entries = current
                lookup = FavoriteSongLookup(current)
            }
            return lookup
        }
    }
}

private class FavoriteSongKeys(val song: SongItem) {
    val identity = song.identity()
    val localSourceKeys = LocalSongSupport.localDuplicateKeys(song)
    val candidateIds = favoriteCandidateIds(song)
}

@Composable
internal fun rememberFavoriteSongLookup(
    playlists: List<LocalPlaylist>,
    context: Context
): FavoriteSongLookup = rememberLazyFavoriteSongLookup(playlists, context).value

@Composable
internal fun rememberLazyFavoriteSongLookup(
    playlists: List<LocalPlaylist>,
    context: Context
): Lazy<FavoriteSongLookup> {
    val favorites = remember(playlists, context) { FavoritesPlaylist.firstOrNull(playlists, context) }
    // 其它歌单的编辑不影响收藏，按需读取的页面也无需在首屏提前构建索引
    return remember(favorites) {
        lazy(LazyThreadSafetyMode.NONE) { FavoriteSongLookup.shared(favorites?.songs.orEmpty()) }
    }
}

/**
 * 整列歌名旁的红心用的索引，在后台建好再用，首屏不用等。还没建好时为 null
 *
 * 收藏变了以后先沿用旧的，免得新索引建好之前整列红心闪一下
 */
@Composable
internal fun rememberFavoriteHeartLookup(playlists: List<LocalPlaylist>, context: Context): State<FavoriteSongLookup?> {
    val favorites = remember(playlists, context) { FavoritesPlaylist.firstOrNull(playlists, context)?.songs.orEmpty() }
    return produceState<FavoriteSongLookup?>(null, favorites) {
        value = withContext(Dispatchers.Default) { FavoriteSongLookup.shared(favorites) }
    }
}

private fun favoriteCandidateIds(song: SongItem): Set<Long> = buildSet {
    // 候选索引只缩小搜索范围，是否收藏仍由仓库的匹配规则决定
    add(song.identity().id)
    song.remoteDownloadIdentityOrNull()?.let { add(it.id) }
    song.matchedSongId?.toLongOrNull()?.let(::add)
}
