package moe.ouom.neriplayer.core.player.state

import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPlaylistsMirrorTest {
    private val mirror = LocalPlaylistsMirror()
    private val playlists = listOf(LocalPlaylist(id = 1L, name = "Favorites", songs = mutableListOf()))

    @Test
    fun `local updates keep readiness while repository snapshots mark it ready`() {
        mirror.publishPlaylists(playlists)
        assertSame(playlists, mirror.playlists.value)
        assertFalse(mirror.ready.value)

        mirror.publishFromRepository(emptyList())
        assertTrue(mirror.playlists.value.isEmpty())
        assertTrue(mirror.ready.value)

        mirror.publishPlaylists(playlists)
        assertTrue(mirror.ready.value)
    }

    @Test
    fun `mark not ready keeps the last playlists`() {
        mirror.publishFromRepository(playlists)
        mirror.markNotReady()

        assertFalse(mirror.ready.value)
        assertSame(playlists, mirror.playlists.value)
    }
}
