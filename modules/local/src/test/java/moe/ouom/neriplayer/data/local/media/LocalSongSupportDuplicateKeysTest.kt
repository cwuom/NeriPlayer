package moe.ouom.neriplayer.data.local.media

import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalSongSupportDuplicateKeysTest {
    @Test
    fun `local references audio ids and source keys become duplicate keys`() {
        val full = song(
            localFilePath = "/music/a.mp3", mediaUri = "FILE:///music/b%20c.mp3", channelId = "LOCAL",
            audioId = " 5 ", sourceStableKey = " key "
        )

        assertEquals(emptySet<String>(), LocalSongSupport.localDuplicateKeys(song(mediaUri = "https://cdn.example.com/a.mp3")))
        assertEquals(
            setOf("ref:/music/a.mp3", "ref:/music/b c.mp3", "audio:5", "source:key"),
            LocalSongSupport.localDuplicateKeys(full, includeMetadataFallback = true)
        )
        assertEquals(
            setOf("ref:Content://media/external/audio/media/9"),
            LocalSongSupport.localDuplicateKeys(song(mediaUri = "Content://media/external/audio/media/9", channelId = "netease", audioId = "5"))
        )
        assertEquals(
            setOf("ref:android.resource://pkg/raw/song"),
            LocalSongSupport.localDuplicateKeys(song(mediaUri = "android.resource://pkg/raw/song", channelId = "local", audioId = " "))
        )
    }

    @Test
    fun `unusual uri spellings fall back to android uri parsing`() {
        fun refs(mediaUri: String) = LocalSongSupport.localDuplicateKeys(song(localFilePath = "/music/x.mp3", mediaUri = mediaUri))

        assertEquals(setOf("ref:/music/x.mp3", "ref:/a b.mp3"), refs("file:///a b.mp3"))
        assertEquals(setOf("ref:/music/x.mp3", "ref:/single/slash.mp3"), refs("file:/single/slash.mp3"))
        assertEquals(setOf("ref:/music/x.mp3", "ref:content:/single"), refs("content:/single"))
        assertEquals(setOf("ref:/music/x.mp3"), refs("https://cdn.example.com/x.mp3"))
        assertEquals(setOf("ref:/music/x.mp3"), refs("file://host"))
        assertEquals(setOf("ref:/music/x.mp3"), refs("relative/x.mp3"))
    }

    @Test
    fun `metadata keys only identify songs that lost every local reference`() {
        val legacy = song(
            album = LocalSongSupport.LOCAL_ALBUM_IDENTITY, localFileName = " Track.MP3 ",
            originalName = "Orig", originalArtist = " Who "
        )
        val relative = song(localFilePath = "relative.mp3", name = " ")
        val hostOnly = song(mediaUri = "file://host")

        assertEquals(emptySet<String>(), LocalSongSupport.localDuplicateKeys(legacy))
        assertEquals(setOf("file:track.mp3|1000", "meta:orig|who|1000"), LocalSongSupport.localDuplicateKeys(legacy, true))
        assertEquals(setOf("file:relative.mp3|1000"), LocalSongSupport.localDuplicateKeys(relative, true))
        assertEquals(setOf("meta:song|artist|1000"), LocalSongSupport.localDuplicateKeys(hostOnly, true))
        assertEquals(emptySet<String>(), LocalSongSupport.localDuplicateKeys(legacy.copy(durationMs = 0), true))
        assertEquals(emptySet<String>(), LocalSongSupport.localDuplicateKeys(hostOnly.copy(artist = " "), true))
    }

    @Test
    fun `songs share a local source when any duplicate key overlaps`() {
        val first = song(localFilePath = "/music/a.mp3", channelId = "local", audioId = "5")
        val moved = song(localFilePath = "/sdcard/a.mp3", channelId = "local", audioId = "5")
        val other = song(localFilePath = "/music/b.mp3", channelId = "local", audioId = "6")
        val legacy = song(album = LocalSongSupport.LOCAL_ALBUM_IDENTITY, localFileName = "a.mp3")
        val remote = song(mediaUri = "https://cdn.example.com/a.mp3")

        assertTrue(LocalSongSupport.hasSameLocalSource(first, moved))
        assertFalse(LocalSongSupport.hasSameLocalSource(first, other))
        assertFalse(LocalSongSupport.hasSameLocalSource(remote, remote))
        assertFalse(LocalSongSupport.hasSameLocalSource(legacy, legacy.copy(id = 2)))
        assertTrue(LocalSongSupport.hasSameLocalSource(legacy, legacy.copy(id = 2), includeMetadataFallback = true))
    }

    @Test
    fun `a shared source no longer proves the same file after MediaStore reuses a row`() {
        val song = song(localFilePath = "/music/A.mp3", mediaUri = "content://media/external/audio/media/7")
        val different = song.copy(localFilePath = "/music/B.mp3")
        val uriOnly = song.copy(localFilePath = null)
        assertTrue(LocalSongSupport.hasSameLocalSource(song, different))
        assertFalse(LocalSongSupport.hasSameLocalFile(song, different))
        assertTrue(LocalSongSupport.hasSameLocalFile(song, uriOnly))
        assertTrue(LocalSongSupport.hasSameLocalFile(uriOnly, song))
        assertTrue(LocalSongSupport.hasSameLocalFile(song, song.copy(mediaUri = "content://media/external/audio/media/9")))
        val fileAlias = different.copy(mediaUri = "file:///music/A.mp3")
        assertTrue(LocalSongSupport.hasSameLocalFile(song, fileAlias))
        assertTrue(LocalSongSupport.hasSameLocalFile(fileAlias, song))
    }

    @Test
    fun `comparing two songs directly agrees with comparing their duplicate keys`() {
        val paths = listOf(null, " ", "/music/a.mp3", "/music//a.mp3", "/music/b.mp3")
        val uris = listOf(null, "file:///music/a.mp3", "content://media/external/audio/media/1", "https://cdn.example.com/a.mp3")
        val sources = listOf(null, " ", "key", " key ")
        val songs = paths.flatMap { path ->
            uris.flatMap { uri ->
                sources.flatMap { source ->
                    listOf("local" to "1", "local" to null, "netease" to "1").map { (channel, audio) ->
                        song(localFilePath = path, mediaUri = uri, channelId = channel, audioId = audio, sourceStableKey = source)
                    }
                }
            }
        }

        val matches = songs.sumOf { first ->
            val keys = LocalSongSupport.localDuplicateKeys(first)
            songs.count { second ->
                val shared = LocalSongSupport.localDuplicateKeys(second).any(keys::contains)
                assertEquals("$first\n$second", shared, LocalSongSupport.hasSameLocalSource(first, second))
                shared
            }
        }
        assertTrue(matches in 1 until songs.size * songs.size)
    }

    @Test
    fun `projected songs are local when addressed locally or filed under a local album`() {
        val names = setOf("Local Files")

        assertTrue(LocalSongSupport.isLocalSong("x", "content://media/1", null, names))
        assertTrue(LocalSongSupport.isLocalSong("local files", null, 0L, names))
        assertTrue(LocalSongSupport.isLocalSong(LocalSongSupport.LOCAL_ALBUM_IDENTITY, "", 0L, emptySet()))
        assertFalse(LocalSongSupport.isLocalSong("Other", null, 0L, names))
        assertFalse(LocalSongSupport.isLocalSong("Local Files", null, 1L, names))
        assertFalse(LocalSongSupport.isLocalSong("Local Files", null, null, names))
        assertFalse(LocalSongSupport.isLocalSong(" ", null, 0L, setOf(" ")))
        assertFalse(LocalSongSupport.isLocalSong("Local Files", "https://cdn.example.com/a.mp3", 0L, names))
    }

    @Test
    fun `explicit source evidence survives in snapshots only for their exact preferred local reference`() {
        listOf(
            "/music/selected.mp3",
            "file:///music/selected.mp3",
            "content://media/external/audio/media/7",
            "android.resource://pkg/raw/song"
        ).forEach { reference ->
            val selected = song(mediaUri = reference).copy(explicitLocalSourceReference = reference)

            assertEquals(reference, LocalSongSupport.validExplicitLocalSourceReference(selected))
            assertEquals(reference, LocalSongSupport.validExplicitLocalSourceReference(null, reference, reference))
        }
    }

    @Test
    fun `an alternate declared file cannot borrow snapshot evidence from the preferred content source`() {
        val preferred = "content://media/external/audio/media/7"
        val file = "/music/selected.mp3"
        val selected = song(localFilePath = file, mediaUri = preferred)

        assertNull(LocalSongSupport.validExplicitLocalSourceReference(selected.copy(explicitLocalSourceReference = file)))
        assertNull(LocalSongSupport.validExplicitLocalSourceReference(file, preferred, file))
        assertEquals(preferred,
            LocalSongSupport.validExplicitLocalSourceReference(selected.copy(explicitLocalSourceReference = preferred)))
        assertEquals(file, LocalSongSupport.validExplicitLocalSourceReference(file, null, file))
    }

    @Test
    fun `missing stale relative network and case changed snapshot markers establish no local evidence`() {
        val preferred = "content://media/external/audio/media/7"
        listOf(null, "", " ", "content://media/external/audio/media/8", "Content://media/external/audio/media/7")
            .forEach { marker ->
                val candidate = song(mediaUri = preferred).copy(explicitLocalSourceReference = marker)
                assertNull(LocalSongSupport.validExplicitLocalSourceReference(candidate))
                assertNull(LocalSongSupport.validExplicitLocalSourceReference(null, preferred, marker))
            }
        listOf("relative/selected.mp3", "https://cdn.example.com/selected.mp3").forEach { reference ->
            assertNull(LocalSongSupport.validExplicitLocalSourceReference(
                song(mediaUri = reference).copy(explicitLocalSourceReference = reference)
            ))
            assertNull(LocalSongSupport.validExplicitLocalSourceReference(null, reference, reference))
        }
        assertNull(LocalSongSupport.validExplicitLocalSourceReference(null, null, preferred))
    }

    private fun song(
        album: String = "Album",
        name: String = "Song",
        artist: String = "Artist",
        originalName: String? = null,
        originalArtist: String? = null,
        localFileName: String? = null,
        localFilePath: String? = null,
        mediaUri: String? = null,
        channelId: String? = null,
        audioId: String? = null,
        sourceStableKey: String? = null
    ) = SongItem(
        id = 1, name = name, artist = artist, album = album, albumId = 0, durationMs = 1_000, coverUrl = null,
        mediaUri = mediaUri, originalName = originalName, originalArtist = originalArtist, localFileName = localFileName,
        localFilePath = localFilePath, channelId = channelId, audioId = audioId, sourceStableKey = sourceStableKey
    )
}
