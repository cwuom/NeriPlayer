package moe.ouom.neriplayer.ui.screen.playlist.history

import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryAction
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryChange
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryEntry
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryMove
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistorySummary
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalPlaylistHistoryFilterTest {
    private fun summary(id: Long, action: LocalPlaylistHistoryAction, fromSync: Boolean = false, revertedBy: Long? = null) =
        LocalPlaylistHistorySummary(
            id = id, time = id, action = action, playlistIds = listOf(1L), playlistNames = listOf("P"),
            revertedBy = revertedBy, fromSync = fromSync
        )

    private val summaries = listOf(
        summary(6, LocalPlaylistHistoryAction.RENAME, fromSync = true),
        summary(5, LocalPlaylistHistoryAction.ADD_SONGS, fromSync = true),
        summary(4, LocalPlaylistHistoryAction.UNDO),
        summary(3, LocalPlaylistHistoryAction.APPLY_SORT),
        summary(2, LocalPlaylistHistoryAction.REMOVE_SONGS),
        summary(1, LocalPlaylistHistoryAction.IMPORT_SCAN)
    )

    private fun ids(source: LocalPlaylistHistorySourceFilter, category: LocalPlaylistHistoryCategory?) =
        filterLocalPlaylistHistory(summaries, source, category).map { it.id }

    @Test
    fun `source and category filters combine`() {
        assertEquals(listOf(6L, 5L, 4L, 3L, 2L, 1L), ids(LocalPlaylistHistorySourceFilter.ALL, null))
        assertEquals(listOf(6L, 5L), ids(LocalPlaylistHistorySourceFilter.SYNC, null))
        assertEquals(listOf(4L, 3L, 2L, 1L), ids(LocalPlaylistHistorySourceFilter.LOCAL, null))
        assertEquals(listOf(5L, 2L), ids(LocalPlaylistHistorySourceFilter.ALL, LocalPlaylistHistoryCategory.SONGS))
        assertEquals(listOf(5L), ids(LocalPlaylistHistorySourceFilter.SYNC, LocalPlaylistHistoryCategory.SONGS))
        assertEquals(emptyList<Long>(), ids(LocalPlaylistHistorySourceFilter.SYNC, LocalPlaylistHistoryCategory.ORDER))
    }

    @Test
    fun `every action belongs to a category`() {
        val categories = LocalPlaylistHistoryAction.entries.associateWith { it.category() }
        assertEquals(LocalPlaylistHistoryCategory.PLAYLIST, categories[LocalPlaylistHistoryAction.DELETE])
        assertEquals(LocalPlaylistHistoryCategory.ORDER, categories[LocalPlaylistHistoryAction.INSERT])
        assertEquals(LocalPlaylistHistoryCategory.IMPORT, categories[LocalPlaylistHistoryAction.IMPORT_BACKUP])
        assertEquals(LocalPlaylistHistoryCategory.UNDO, categories[LocalPlaylistHistoryAction.ROLLBACK])
    }

    @Test
    fun `a shared entry undone in one playlist only looks undone in that playlist`() {
        val shared = summary(1, LocalPlaylistHistoryAction.RENAME, fromSync = true)
            .copy(playlistIds = listOf(1L, 2L), partiallyRevertedBy = mapOf("1" to 2L))
        val rollback = summary(2, LocalPlaylistHistoryAction.ROLLBACK).copy(revertOf = listOf(1L))
        val all = listOf(rollback, shared)
        assertEquals(setOf(1L), effectivelyRevertedIds(all, playlistId = 1L))
        assertEquals(emptySet<Long>(), effectivelyRevertedIds(all, playlistId = 2L))
        assertEquals(emptySet<Long>(), effectivelyRevertedIds(all))
    }

    @Test
    fun `an undo that was itself undone leaves the original active`() {
        val chain = listOf(
            summary(3, LocalPlaylistHistoryAction.UNDO, revertedBy = null).copy(revertOf = listOf(2L)),
            summary(2, LocalPlaylistHistoryAction.UNDO, revertedBy = 3L).copy(revertOf = listOf(1L)),
            summary(1, LocalPlaylistHistoryAction.REMOVE_SONGS, revertedBy = 2L)
        )
        assertEquals(setOf(2L), effectivelyRevertedIds(chain))
    }

    @Test
    fun `revert confirmation counts only existing playlists in scope`() {
        val restore = summary(9, LocalPlaylistHistoryAction.UNDO).copy(playlistIds = listOf(1L, 2L), createdPlaylistIds = listOf(1L, 2L, 3L))
        val playlists = listOf(LocalPlaylist(id = 1L, name = "A"), LocalPlaylist(id = 2L, name = "B"))
        assertEquals(listOf(1L, 2L), playlistsDeletedByRevert(restore, null, playlists).map { it.id })
        assertEquals(listOf(2L), playlistsDeletedByRevert(restore, 2L, playlists).map { it.id })
        assertEquals(emptyList<Long>(), playlistsDeletedByRevert(restore, 3L, playlists).map { it.id })
    }

    @Test
    fun `expanded details resolve moved songs through one name table`() {
        fun song(id: Long, name: String) = SongItem(
            id = id, name = name, artist = "A", album = "", albumId = 0L, durationMs = 0L, coverUrl = null
        )
        val songs = (1L..3L).map { song(it, "S$it") }
        val playlists = listOf(
            LocalPlaylist(id = 1L, name = "P", songs = songs.toMutableList()),
            LocalPlaylist(id = 2L, name = "O", songs = mutableListOf(song(9L, "Other")))
        )
        val names = currentSongNamesByKey(playlists, listOf(1L))
        assertEquals(3, names.size)
        val moves = songs.reversed().map { LocalPlaylistHistoryMove(it.stableKey(), null, 0) } +
            LocalPlaylistHistoryMove("gone", null, 0)
        val entry = LocalPlaylistHistoryEntry(
            id = 1L,
            time = 1L,
            action = LocalPlaylistHistoryAction.REORDER,
            changes = listOf(LocalPlaylistHistoryChange(playlistId = 1L, nameBefore = "P", nameAfter = "P", moves = moves))
        )

        assertEquals(
            listOf(AppR.string.playlist_history_section_moved to listOf("S3", "S2", "S1")),
            historyDetailSections(entry, names)
        )
    }
}
