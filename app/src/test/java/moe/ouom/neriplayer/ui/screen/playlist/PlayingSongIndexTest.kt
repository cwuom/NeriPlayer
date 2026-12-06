package moe.ouom.neriplayer.ui.screen.playlist

import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import org.junit.Assert.assertEquals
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
                indexOfPlayingSong(songs, current)
            )
        }
        assertEquals(-1, indexOfPlayingSong(songs, null))
        assertEquals(-1, indexOfPlayingSong(emptyList(), songs.first()))
    }

    @Test
    fun `a same-file local copy resolves to the first matching row`() {
        val songs = songs()
        val copy = local(99L, "file:///storage/emulated/0/Music/My%20Song.flac").copy(localFilePath = null)
        assertEquals(songs.indexOfFirst { it.id == 30L }, indexOfPlayingSong(songs, copy))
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
