package moe.ouom.neriplayer.core.download.catalog

import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DownloadedSongFirstMatchesTest {
    private val matches = DownloadedSongFirstMatches()

    @Test
    fun `every kind of song gets the same entry as a walk through the catalog`() {
        val catalog = catalogOfEveryKind()
        val references = catalog.flatMap { listOfNotNull(it.filePath, it.mediaUri) } + "/music/unknown.mp3"
        var found = 0
        listOf(catalog, catalog.reversed()).forEach { songs ->
            wantedSongs().forEach { song ->
                references.forEach { reference ->
                    val expected = songs.firstOrNull { it.filePath == reference || matchesDownloadedSong(song, it) }
                    if (expected != null) found++
                    assertSame("$song at $reference", expected, matches.find(songs, song, reference))
                }
            }
        }
        assertTrue("only $found matches", found > 100)
    }

    @Test
    fun `an old entry without a source is found after the file was renamed`() {
        val old = downloaded(1L, "/old/a.mp3").copy(stableKey = null, sourceIdentityAlbum = null, sourceChannelId = null)
        val catalog = listOf(downloaded(2L, "/old/b.mp3"), old)
        val restored = song(1L).copy(sourceStableKey = "1|netease|", localFilePath = "/new/renamed.mp3")

        repeat(3) { assertSame(old, matches.find(catalog, restored, "/new/renamed.mp3")) }
    }

    @Test
    fun `another song that only shares the media address is not taken`() {
        val other = downloaded(1L, "").copy(mediaUri = "content://docs/7")

        repeat(3) { assertEquals(null, matches.find(listOf(other), song(2L), "content://docs/7")) }
    }

    @Test
    fun `looking up a whole library does not walk it for every song`() {
        val songs = CountingList(List(500) { index -> downloaded(index + 1L, "/music/$index.mp3") })

        songs.indices.forEach { index -> matches.find(songs, song(index + 1L), "/music/$index.mp3") }

        assertTrue("read ${songs.reads} entries", songs.reads < songs.size * 4)
    }

    @Test
    fun `a changed catalog is looked up afresh`() {
        val first = listOf(downloaded(1L, "/music/a.mp3"))
        val second = listOf(downloaded(1L, "/music/b.mp3"))

        repeat(3) { assertSame(first.single(), matches.find(first, song(1L), "/music/a.mp3")) }
        repeat(3) { assertSame(second.single(), matches.find(second, song(1L), "/music/a.mp3")) }
    }

    private fun catalogOfEveryKind(): List<DownloadedSong> = listOf(
        downloaded(1L, "/music/a.mp3"),
        downloaded(1L, "/music/a (1).mp3"),
        downloaded(2L, "/music/b.mp3").copy(mediaUri = "content://docs/2"),
        downloaded(3L, "/music/c.mp3").copy(stableKey = null, sourceIdentityAlbum = null, sourceChannelId = null),
        downloaded(3L, "/music/c2.mp3").copy(stableKey = null, sourceIdentityAlbum = null),
        downloaded(4L, "").copy(mediaUri = "content://docs/4", stableKey = "local-4", sourceChannelId = null),
        downloaded(5L, "/music/e.mp3").copy(
            stableKey = null, sourceIdentityAlbum = null, sourceChannelId = "bilibili", sourceSubAudioId = "9"
        ),
        downloaded(1L, "/music/same-id.mp3").copy(
            stableKey = "1|bilibili|", sourceIdentityAlbum = "bilibili", sourceChannelId = "bilibili"
        )
    )

    private fun wantedSongs(): List<SongItem> = (1L..6L).flatMap { id ->
        val remote = song(id)
        val local = remote.copy(album = LocalSongSupport.LOCAL_ALBUM_IDENTITY, channelId = null, audioId = null)
        listOf(
            remote,
            remote.copy(sourceStableKey = "$id|netease|", localFilePath = "/music/renamed.mp3"),
            remote.copy(channelId = "bilibili", album = "bilibili", subAudioId = "9"),
            local,
            local.copy(localFilePath = "/music/b.mp3"),
            local.copy(mediaUri = "content://docs/$id"),
            local.copy(sourceStableKey = "local-$id")
        )
    }

    private fun song(id: Long) = SongItem(
        id = id,
        name = "Song $id",
        artist = "Artist",
        album = "netease",
        albumId = 0L,
        durationMs = 180_000L,
        coverUrl = null,
        channelId = "netease",
        audioId = id.toString()
    )

    private fun downloaded(id: Long, filePath: String) = DownloadedSong(
        id = id,
        name = "Song $id",
        artist = "Artist",
        album = "netease",
        filePath = filePath,
        fileSize = 4L,
        downloadTime = 1L,
        durationMs = 180_000L,
        stableKey = "$id|netease|",
        sourceIdentityAlbum = "netease",
        sourceChannelId = "netease",
        sourceAudioId = id.toString()
    )

    private class CountingList(private val songs: List<DownloadedSong>) : AbstractList<DownloadedSong>() {
        var reads = 0
            private set
        override val size: Int get() = songs.size
        override fun get(index: Int): DownloadedSong = songs[index].also { reads++ }
    }
}
