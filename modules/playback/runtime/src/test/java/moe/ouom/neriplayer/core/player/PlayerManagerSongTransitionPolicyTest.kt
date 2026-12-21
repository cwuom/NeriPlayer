package moe.ouom.neriplayer.core.player

import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito.never
import org.mockito.Mockito.spy
import org.mockito.Mockito.verify

class PlayerManagerSongTransitionPolicyTest {
    @Test
    fun `previous progress is saved only when song identity changes`() {
        val previous = song(1L)

        assertNull(previousSongForLongFormProgress(null, song(2L)))
        assertNull(previousSongForLongFormProgress(previous, song(1L)))
        assertSame(previous, previousSongForLongFormProgress(previous, song(2L)))
        assertSame(previous, previousSongForLongFormProgress(previous, null))
    }

    @Test
    fun `playlist play attribution requires the current song in that playlist`() {
        val song = song(1L)
        val source = LocalPlaylistPlaybackSource(
            playlistId = 77L,
            songs = listOf(song)
        )

        assertNull(localPlaylistIdForSong(null, song))
        assertEquals(77L, localPlaylistIdForSong(source, song))
        assertNull(localPlaylistIdForSong(source, song(2L)))
        assertNull(localPlaylistIdForSong(source, null))
    }

    @Test
    fun `selecting or shuffling an original song never resolves unrelated identities`() {
        val other = spy(song(2L))
        val first = song(1L)
        val last = song(3L)
        val songs = mutableListOf(first, other, last)
        val source = LocalPlaylistPlaybackSource(77L, songs)
        songs.clear()

        assertEquals(77L, localPlaylistIdForSong(source, last))
        assertEquals(77L, localPlaylistIdForSong(source, first))
        assertEquals(77L, localPlaylistIdForSong(source, last.copy(customName = "renamed")))
        verify(other, never()).mediaUri
    }

    @Test
    fun `inserted songs do not inherit attribution by id and migrated copies keep the original key`() {
        val original = song(75L).copy(channelId = "netease", album = "Netease", audioId = "75")
        val local = original.copy(id = 121L, sourceStableKey = "75|netease|", localFilePath = "/music/75.flac")
        val unrelated = song(75L).copy(channelId = "local", localFilePath = "/music/something-else.flac")
        val input = mutableListOf(original, song(76L))
        val source = LocalPlaylistPlaybackSource(19L, input)
        input.add(unrelated)
        assertNull(localPlaylistIdForSong(source, unrelated))
        assertEquals(19L, localPlaylistIdForSong(source, local))
        assertEquals(19L, localPlaylistIdForSong(source, original))
        assertNull(localPlaylistIdForSong(source, null))
    }

    private fun song(id: Long) = SongItem(
        id = id,
        name = "song $id",
        artist = "artist",
        album = "album",
        albumId = 1L,
        durationMs = 60_000L,
        coverUrl = null
    )
}
