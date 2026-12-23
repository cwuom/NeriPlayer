package moe.ouom.neriplayer.engine.playlist

import moe.ouom.neriplayer.data.local.playlist.sort.matchPlaylistOrder
import moe.ouom.neriplayer.data.local.playlist.sort.parsePlaylistOrderText
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryMove
import moe.ouom.neriplayer.data.playlist.history.applyHistoryMoves
import moe.ouom.neriplayer.data.playlist.history.computeHistoryMoves

/** 一首歌被挪动前的位置；[previousKey] 是它前面那首，为空表示原来在最上面 */
class PlaylistMove(val key: String, val previousKey: String?, val index: Int)

/** 只记真正挪过的歌，几千首的歌单拖一首也只有一条 */
object PlaylistMoves {
    fun between(before: List<String>, after: List<String>): List<PlaylistMove> =
        computeHistoryMoves(before, after).map { PlaylistMove(it.key, it.previousKey, it.beforeIndex) }

    /** 期间有增删时尽量放回原处，不会丢歌 */
    fun revert(current: List<String>, moves: List<PlaylistMove>): List<String> =
        applyHistoryMoves(current, moves.map { LocalPlaylistHistoryMove(it.key, it.previousKey, it.index) })
}

class OrderFileSong(val title: String, val artist: String)

/** [order] 是歌单里每首歌的新顺序，文件没提到的留在末尾 */
class OrderFileMatch(val order: List<Int>, val matched: Int, val unmatched: List<String>, val isTooLong: Boolean)

/** 按 TXT 或 CSV 里的歌名重排歌单 */
object OrderFile {
    fun match(songs: List<OrderFileSong>, text: String): OrderFileMatch {
        val parsed = parsePlaylistOrderText(text)
        if (parsed.tooManyEntries) return OrderFileMatch(emptyList(), 0, emptyList(), isTooLong = true)
        val items = songs.mapIndexed { index, song ->
            SongItem(id = index.toLong(), name = song.title, artist = song.artist, album = "", albumId = 0L, durationMs = 0L, coverUrl = null)
        }
        val match = matchPlaylistOrder(items, parsed.entries)
        return OrderFileMatch(match.orderedSongs.map { it.id.toInt() }, match.matchedCount, match.unmatchedEntries, isTooLong = false)
    }
}
