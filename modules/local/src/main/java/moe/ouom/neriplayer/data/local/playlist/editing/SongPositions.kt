package moe.ouom.neriplayer.data.local.playlist.editing

import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.source.hasConflictingMediaStorePath
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem

/** 一批歌各在 [songs] 的哪个位置，不用每首都从头找一遍 */
internal class SongPositions(private val songs: List<SongItem>) {
    private val byIdentity: Map<SongIdentity, Int> by lazy(LazyThreadSafetyMode.NONE) {
        HashMap<SongIdentity, Int>(songs.size * 2).apply { songs.forEachIndexed { index, song -> putIfAbsent(song.identity(), index) } }
    }

    /** 本地文件换过标识也可能是同一首，只能挨个比 */
    fun of(song: SongItem): Int? {
        if (!LocalSongSupport.isLocalSong(song, null)) return byIdentity[song.identity()]
        return songs.indexOfFirst { it.sameIdentityAs(song) && !it.hasConflictingMediaStorePath(song) }
            .takeIf { it >= 0 }
    }
}
