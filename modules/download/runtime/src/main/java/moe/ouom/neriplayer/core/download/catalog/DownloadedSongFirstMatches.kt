package moe.ouom.neriplayer.core.download.catalog

import java.lang.ref.WeakReference
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedSong

private const val POSITION_BITS = 32
private const val POSITION_MASK = 0xFFFF_FFFFL

/**
 * 找目录里第一个对得上的条目，结果和从头遍历一样
 *
 * 启动时会对整个曲库逐首调用，每次都遍历的话，几千首歌就是上千万次比对。
 * 同一份目录第二次来查时才建索引，目录一直在变就照旧遍历
 */
internal class DownloadedSongFirstMatches {
    private class Lookup(songs: List<DownloadedSong>) {
        private val source = WeakReference(songs)

        /** 高 32 位是键的哈希，低 32 位是目录里的位置；哈希相同的都会再核对一遍 */
        @Volatile
        var positions: LongArray? = null

        fun isFor(songs: List<DownloadedSong>): Boolean = source.get() === songs
    }

    @Volatile
    private var lookup = Lookup(emptyList())

    fun find(songs: List<DownloadedSong>, song: SongItem, storedReference: String): DownloadedSong? {
        val current = lookup.takeIf { it.isFor(songs) }
        if (current == null) {
            lookup = Lookup(songs)
            return songs.firstOrNull { matchesStoredSong(song, storedReference, it) }
        }
        val positions = current.positions ?: indexPositions(songs).also { current.positions = it }
        return (downloadedSongMatchKeys(song) + downloadedSongReferenceMatchKey(storedReference))
            .flatMapTo(sortedSetOf()) { key -> positions.of(key) }
            .firstNotNullOfOrNull { position ->
                songs[position].takeIf { matchesStoredSong(song, storedReference, it) }
            }
    }

    private fun indexPositions(songs: List<DownloadedSong>): LongArray = songs.flatMapIndexed { position, song ->
        downloadedSongMatchKeys(song).map { key -> key.hashPrefix() or position.toLong() }
    }.toLongArray().apply { sort() }

    private fun LongArray.of(key: String): List<Int> {
        val prefix = key.hashPrefix()
        val found = binarySearch(prefix)
        val start = if (found < 0) -found - 1 else found
        return (start until size).asSequence()
            .map(::get)
            .takeWhile { entry -> entry and POSITION_MASK.inv() == prefix }
            .map { entry -> (entry and POSITION_MASK).toInt() }
            .toList()
    }

    private fun String.hashPrefix(): Long = hashCode().toLong() shl POSITION_BITS
}

private fun matchesStoredSong(song: SongItem, storedReference: String, downloadedSong: DownloadedSong): Boolean =
    downloadedSong.filePath == storedReference || matchesDownloadedSong(song, downloadedSong)
