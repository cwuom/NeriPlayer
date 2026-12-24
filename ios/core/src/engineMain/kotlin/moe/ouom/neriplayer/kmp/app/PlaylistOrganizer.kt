package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortField
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortOrder
import moe.ouom.neriplayer.engine.playlist.OrderFile
import moe.ouom.neriplayer.engine.playlist.OrderFileSong
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.PlaylistAction
import moe.ouom.neriplayer.kmp.library.sortSongs
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded

/** 按文件排出来的新顺序，[songs] 里没被文件提到的排在末尾 */
data class OrderPreview(val songs: List<Song>, val matched: Int, val unmatched: List<String>, val isTooLong: Boolean)

/**
 * 歌单的排序方式和手动整理。
 *
 * 排序方式只影响显示和播放顺序，不改歌单里存的自定义顺序；要固定下来得显式保存一次
 */
class PlaylistOrganizer internal constructor(private val library: LibraryStore) {
    @Throws(NeriException::class, CancellationException::class)
    suspend fun order(playlistId: Long): LocalPlaylistSortOrder = guarded { savedOrder(playlistId) }

    private suspend fun savedOrder(playlistId: Long) = LocalPlaylistSortOrder.decode(library.value(orderKey(playlistId)))

    @Throws(NeriException::class, CancellationException::class)
    suspend fun setOrder(playlistId: Long, field: LocalPlaylistSortField, descending: Boolean) = guarded {
        val order = LocalPlaylistSortOrder(field, descending)
        library.setValue(orderKey(playlistId), order.encode().takeIf { order != LocalPlaylistSortOrder.Default })
        library.notifyChanged()
    }

    /** 按记住的排序方式排好的歌 */
    internal suspend fun songs(playlistId: Long): List<Song> {
        val order = savedOrder(playlistId)
        val songs = library.playlistSongs(playlistId)
        if (order.field == LocalPlaylistSortField.CUSTOM) return sortSongs(songs, order, emptyMap())
        val facts = library.songFacts(playlistId)
        return withContext(Dispatchers.Default) { sortSongs(songs, order, facts) }
    }

    /** 把现在看到的顺序存成歌单自己的顺序 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun keepOrder(playlistId: Long) = guarded {
        library.reorderPlaylist(playlistId, songs(playlistId).map { it.key }, PlaylistAction.APPLY_SORT)
        library.setValue(orderKey(playlistId), null)
        library.notifyChanged()
    }

    /** [text] 是 TXT 或 CSV 的内容，每行一首歌 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun previewOrder(playlistId: Long, text: String): OrderPreview = guarded {
        val songs = library.playlistSongs(playlistId)
        withContext(Dispatchers.Default) {
            val match = OrderFile.match(songs.map { OrderFileSong(it.title, it.artist) }, text)
            OrderPreview(match.order.map(songs::get), match.matched, match.unmatched, match.isTooLong)
        }
    }

    /** 预览之后歌单变过的话，旧顺序不能盖上去 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun applyOrder(playlistId: Long, preview: OrderPreview) = guarded {
        val keys = preview.songs.map { it.key }
        if (library.playlistSongs(playlistId).map { it.key }.toSet() != keys.toSet()) throw NeriException(ErrorKind.STORAGE, "playlist changed after preview")
        library.reorderPlaylist(playlistId, keys, PlaylistAction.APPLY_SORT)
        library.setValue(orderKey(playlistId), null)
        library.notifyChanged()
    }

    /** 把 [keys] 挪到第 [position] 位开始的地方，从 1 数，位置按挪完之后的列表算 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun move(playlistId: Long, keys: List<String>, position: Int) = guarded {
        val current = library.playlistSongs(playlistId).map { it.key }
        val chosen = keys.toHashSet()
        val (moved, rest) = current.partition { it in chosen }
        val at = (position - 1).coerceIn(0, rest.size)
        library.reorderPlaylist(playlistId, rest.take(at) + moved + rest.drop(at), PlaylistAction.INSERT)
    }

    private fun orderKey(playlistId: Long) = "playlist_sort_$playlistId"
}
