package moe.ouom.neriplayer.data.model.heartbeat

import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.dislikeArtistKey
import org.junit.Assert.assertEquals
import org.junit.Test

class DislikeArtistKeyTest {

    @Test
    fun `structured artists contribute individual id and name keys alongside the legacy combination`() {
        val song = song("other artist").copy(
            neteaseArtists = listOf(
                NeteaseArtistSummary(7L, " Beta "),
                NeteaseArtistSummary(0L, " Alpha "),
                NeteaseArtistSummary(8L, " "),
                NeteaseArtistSummary(-1L, ""),
            ),
        )

        assertEquals(
            setOf("netease-artist:7", "artist:beta", "artist:alpha", "netease-artist:8", "alpha/beta"),
            song.dislikeArtistKeys(),
        )
    }

    @Test
    fun `display artist split provides individual fallback keys and preserves the legacy string`() {
        val song = song(" Beta // Alpha /  ")
        val keys = setOf("artist:beta", "artist:alpha", "beta // alpha /")

        assertEquals(keys, song.dislikeArtistKeys())
        assertEquals(keys, song.copy(neteaseArtists = null).dislikeArtistKeys())
    }

    @Test
    fun `new artist key chooses the provider id when present`() {
        assertEquals("netease-artist:7", dislikeArtistKey(7L, " Alpha "))
        assertEquals("artist:alpha", dislikeArtistKey(0L, " Alpha "))
    }

    private fun song(artist: String) = SongItem(
        id = 1L,
        name = "song",
        artist = artist,
        album = "album",
        albumId = 1L,
        durationMs = 1_000L,
        coverUrl = null,
    )
}
