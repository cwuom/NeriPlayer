package moe.ouom.neriplayer.data.local.library

import java.util.IdentityHashMap
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalAlbumSummary
import moe.ouom.neriplayer.data.model.library.LocalTrackTags

/** 歌曲在“专辑曲序”里的位置；[albumRank] 只用来分开同名的专辑，专辑之间谁先谁后由调用方按名字决定 */
data class LocalAlbumSortPosition(val albumRank: Int, val track: Long) : Comparable<LocalAlbumSortPosition> {
    override fun compareTo(other: LocalAlbumSortPosition): Int =
        compareValuesBy(this, other, { it.albumRank }, { it.track })
}

/**
 * 给 [songs] 逐首算出专辑曲序里的位置，返回的列表和 [songs] 一一对应
 *
 * 哪些歌算同一张专辑、曲目号取多少，直接用专辑页的归类结果，两边不会对不上。
 * 不属于任何专辑的歌按所在目录分开，再看各自的编号；在线歌曲没有目录，排在同名的本地专辑后面
 */
fun localAlbumSortPositions(
    songs: List<SongItem>,
    tagsOf: (SongItem) -> LocalTrackTags?,
    directoryOf: (SongItem) -> String? = { localSongDirectory(it, tagsOf(it)) }
): List<LocalAlbumSortPosition> {
    // 归类和名次都不能取决于歌单当前的顺序，否则把倒序结果存成自定义顺序后再排一次会得到另一个结果
    val localSongs = songs.filter { LocalSongSupport.isLocalSong(it) }
        .map { it to localTrackTagKey(it).orEmpty() }
        .sortedBy { (_, key) -> key }
        .map { (song, _) -> song }
    // 这里只关心歌手是否相同，不显示名字，所以不需要本地化的“未知艺术家”
    val albums = buildLocalAlbums(localSongs, tagsOf, directoryOf, unknownArtist = "")
        .filterNot { it.isUnknown }
        .sortedWith(compareBy(NaturalNameOrder) { album: LocalAlbumSummary -> album.artist }.thenBy { it.key })
    val positions = IdentityHashMap<SongItem, LocalAlbumSortPosition>(songs.size)
    albums.forEachIndexed { rank, album ->
        album.tracks.forEach { track ->
            positions[track.song] = LocalAlbumSortPosition(rank, albumTrackPosition(track.discNumber, track.trackNumber))
        }
    }
    val loose = songs.filterNot(positions::containsKey)
    val directories = loose.mapNotNull(directoryOf).distinct().sortedWith(NaturalNameOrder)
    val rankOfDirectory = directories.withIndex().associate { (index, directory) -> directory to albums.size + index }
    loose.forEach { song ->
        val rank = directoryOf(song)?.let(rankOfDirectory::get) ?: Int.MAX_VALUE
        positions[song] = LocalAlbumSortPosition(rank, localAlbumTrackSortPosition(song, tagsOf(song)))
    }
    return songs.map(positions::getValue)
}
