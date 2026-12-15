package moe.ouom.neriplayer.ui.screen.playlist

import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.playback.SongIdentityLookup
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PlayingSongIndexTest {
    @Test
    fun `playing position matches the per-row identity scan for every song representation`() {
        val songs = songs()
        val queries = songs + listOf(
            remote(1L).copy(name = "Renamed"),
            local(31L, "/storage/emulated/0/Music/Other Song.flac"),
            remote(404L)
        )
        queries.forEach { current ->
            assertEquals(
                "当前=$current",
                songs.indexOfFirst { it.sameIdentityAs(current) },
                SongIdentityLookup.forSong(current).firstIndexIn(songs)
            )
        }
        assertEquals(-1, SongIdentityLookup.forSong(null).firstIndexIn(songs))
        assertEquals(-1, SongIdentityLookup.forSong(songs.first()).firstIndexIn(emptyList()))
    }

    @Test
    fun `a same-file local copy resolves to the first matching row`() {
        val songs = songs()
        val copy = local(99L, "file:///storage/emulated/0/Music/My%20Song.flac").copy(localFilePath = null)
        assertEquals(songs.indexOfFirst { it.id == 30L }, SongIdentityLookup.forSong(copy).firstIndexIn(songs))
    }

    @Test
    fun `a new file alias can match an earlier row even when the media identity stays the same`() {
        val path = "/storage/emulated/0/Music/Duplicate.flac"
        val current = local(42L, "content://media/external/audio/media/42")
        val updated = current.copy(localFilePath = path)
        val songs = listOf(local(1L, path), current)
        assertEquals(current.identity(), updated.identity())
        val before = SongIdentityLookup.forSong(current)
        val after = SongIdentityLookup.forSong(updated)
        assertNotEquals(before, after)
        assertEquals(1, before.firstIndexIn(songs))
        assertEquals(0, after.firstIndexIn(songs))
    }

    private fun songs(): List<SongItem> {
        val ref = ServerSongRef("00000000-0000-0000-0000-000000000002", "track")
        return listOf(
            remote(1L),
            remote(2L).copy(album = "bilibili", channelId = "bilibili"),
            remote(3L).copy(
                album = "youtubeMusic", channelId = "youtubeMusic", audioId = "dQw4w9WgXcQ",
                mediaUri = "https://music.youtube.com/watch?v=dQw4w9WgXcQ"
            ),
            remote(4L).copy(album = "Server", channelId = ServerSongRef.CHANNEL, audioId = ref.audioId, mediaUri = ref.mediaUri),
            local(30L, "/storage/emulated/0/Music/My Song.flac"),
            local(32L, "content://media/external/audio/media/32"),
            remote(1L).copy(name = "Duplicate row")
        )
    }

    private fun remote(id: Long) = SongItem(
        id = id, name = "Song $id", artist = "Artist", album = "netease", albumId = 0L,
        durationMs = 60_000L, coverUrl = null, channelId = "netease", audioId = id.toString()
    )

    private fun local(id: Long, reference: String) = remote(id).copy(
        album = "__local_files__", channelId = "local", audioId = null,
        mediaUri = reference, localFilePath = reference.takeIf { it.startsWith("/") }
    )
}
