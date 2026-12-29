package moe.ouom.neriplayer.ui.screen.playlist

import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPlaylistPendingChangeTest {
    private fun songs(vararg ids: Long) = ids.map { SongIdentity(it, "netease", null) }

    @Test
    fun `a change is shown once the saved list looks as expected`() {
        assertFalse(isLocalPlaylistChangeShown(songs(1, 2), songs(2, 1), emptySet()))
        assertTrue(isLocalPlaylistChangeShown(songs(2, 1), songs(2, 1), emptySet()))
        assertFalse(isLocalPlaylistChangeShown(songs(1), null, emptySet()))
    }

    @Test
    fun `a song added meanwhile does not hide the result of a deletion`() {
        val removed = songs(1, 2).toSet()
        assertFalse(isLocalPlaylistChangeShown(songs(1, 2), emptyList(), removed))
        assertTrue(isLocalPlaylistChangeShown(songs(3), emptyList(), removed))
        assertTrue(isLocalPlaylistChangeShown(emptyList(), emptyList(), removed))
    }

    @Test
    fun `a finished reorder waits only for the newest list and not for the exact order`() {
        fun items(vararg ids: Long) = ids.map { SongItem(it, "Song $it", "Artist", "Album", 1L, 0L, null) }
        val wanted = songs(2, 1)
        val saved = items(2, 1, 3)

        assertFalse("still saving", isLocalPlaylistReorderSettled(wanted, null, saved, saved))
        assertFalse("an older drag was saved", isLocalPlaylistReorderSettled(wanted, songs(2, 1), saved, saved))
        assertFalse("the page still has the old list", isLocalPlaylistReorderSettled(wanted, wanted, items(1, 2), saved))
        assertTrue(isLocalPlaylistReorderSettled(wanted, wanted, saved, saved))
        assertFalse("nothing was dragged", isLocalPlaylistReorderSettled(null, null, saved, saved))
    }
}
