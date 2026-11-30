package moe.ouom.neriplayer.data.playlist.history

import kotlin.random.Random
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPlaylistHistoryDiffTest {
    private fun song(id: Long, lyric: String? = null, edited: Boolean? = false) = SongItem(
        id = id, name = "Song $id", artist = "Artist", album = "Album", albumId = 0L, durationMs = 1000L,
        coverUrl = null, matchedLyric = lyric, lyricSyncEdited = edited
    )

    private fun playlist(id: Long, name: String, vararg songIds: Long) =
        LocalPlaylist(id = id, name = name, songs = songIds.map { song(it) }.toMutableList())

    @Test
    fun `dragging one song records a single move that restores the original order`() {
        val before = (1..8).map { "k$it" }
        val after = before.toMutableList().apply { add(1, removeAt(6)) }
        val moves = computeHistoryMoves(before, after)
        assertEquals(1, moves.size)
        assertEquals("k7", moves.single().key)
        assertEquals(before, applyHistoryMoves(after, moves))
    }

    @Test
    fun `shuffled large playlists replay back exactly`() {
        val before = (1..3_000).map { "k$it" }
        val after = before.shuffled(Random(42))
        assertEquals(before, applyHistoryMoves(after, computeHistoryMoves(before, after)))
        assertEquals(emptyList<LocalPlaylistHistoryMove>(), computeHistoryMoves(before, before))
    }

    @Test
    fun `fully reversed huge playlists replay back exactly`() {
        // 倒序时几乎每首都是移动记录，逐首 indexOf 回放是平方复杂度，五万首要好几秒
        val before = (1..50_000).map { "k$it" }
        val after = before.reversed()
        assertEquals(before, applyHistoryMoves(after, computeHistoryMoves(before, after)))
    }

    @Test
    fun `replay tolerates songs added and removed after the reorder`() {
        val before = listOf("a", "b", "c", "d", "e")
        val after = listOf("e", "a", "b", "c", "d")
        val moves = computeHistoryMoves(before, after)
        // 之后删了 b、在最前面加了 x
        val current = listOf("x", "e", "a", "c", "d")
        assertEquals(listOf("x", "a", "c", "d", "e"), applyHistoryMoves(current, moves))
    }

    @Test
    fun `diff detects create delete rename add remove and ignores metadata only edits`() {
        val keep = playlist(1, "Keep", 1, 2, 3)
        val renamed = playlist(2, "Old", 4)
        val doomed = playlist(3, "Doomed", 5, 6)
        val before = listOf(keep, renamed, doomed)
        val after = listOf(
            keep.copy(songs = mutableListOf(song(1), song(3), song(7))),
            renamed.copy(name = "New"),
            playlist(4, "Fresh", 8)
        )
        val changes = diffLocalPlaylists(before, after).associateBy { it.playlistId }

        assertEquals(listOf(1), changes.getValue(1).removed.map { it.index })
        assertEquals(listOf("Song 7"), changes.getValue(1).added.map { it.name })
        assertTrue(changes.getValue(2).renamed)
        assertTrue(changes.getValue(3).deleted)
        assertEquals(2, changes.getValue(3).deletedPlaylist?.songs?.size)
        assertTrue(changes.getValue(4).created)

        val metadataOnly = listOf(keep.copy(songs = keep.songs.map { it.copy(durationMs = 9_999L) }.toMutableList()))
        assertEquals(emptyList<LocalPlaylistHistoryChange>(), diffLocalPlaylists(listOf(keep), metadataOnly))
    }

    @Test
    fun `removed songs drop cached lyrics but keep edited and legacy lyrics`() {
        assertNull(song(1, lyric = "cached", edited = false).compactForHistory().matchedLyric)
        assertEquals("mine", song(2, lyric = "mine", edited = true).compactForHistory().matchedLyric)
        assertEquals("legacy", song(3, lyric = "legacy", edited = null).compactForHistory().matchedLyric)
    }

    @Test
    fun `actions are inferred from the shape of the change`() {
        val base = playlist(1, "P", 1, 2, 3)
        fun infer(after: LocalPlaylist) = inferLocalPlaylistHistoryAction(diffLocalPlaylists(listOf(base), listOf(after)))
        assertEquals(LocalPlaylistHistoryAction.ADD_SONGS, infer(base.copy(songs = (base.songs + song(9)).toMutableList())))
        assertEquals(LocalPlaylistHistoryAction.REMOVE_SONGS, infer(base.copy(songs = base.songs.drop(1).toMutableList())))
        assertEquals(LocalPlaylistHistoryAction.REORDER, infer(base.copy(songs = base.songs.reversed().toMutableList())))
        assertEquals(LocalPlaylistHistoryAction.RENAME, infer(base.copy(name = "Q")))
    }
}
