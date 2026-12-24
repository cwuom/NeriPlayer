package moe.ouom.neriplayer.ui.screen.playlist

import moe.ouom.neriplayer.data.model.SongIdentity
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
}
