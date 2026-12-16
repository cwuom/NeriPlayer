package moe.ouom.neriplayer.ui.screen.local

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.library.buildLocalAlbums
import moe.ouom.neriplayer.data.local.library.buildLocalFolderTree
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalLibrarySnapshot
import moe.ouom.neriplayer.data.model.library.LocalTrackTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalLibraryPresentationTest {

    private fun song(path: String, album: String) = SongItem(
        id = path.hashCode().toLong(), name = path.substringAfterLast('/'), artist = "Artist", album = album, albumId = 0L,
        durationMs = 1_000L, coverUrl = null, mediaUri = path, localFilePath = path, localFileName = path.substringAfterLast('/')
    )

    private fun snapshot(songs: List<SongItem>, tags: Map<SongItem, LocalTrackTags> = emptyMap()): LocalLibrarySnapshot {
        val directoryOf: (SongItem) -> String? = { it.localFilePath?.substringBeforeLast('/') }
        return LocalLibrarySnapshot(
            songs = songs,
            albums = buildLocalAlbums(songs, tags::get, directoryOf, "Unknown Artist"),
            folders = buildLocalFolderTree(songs, directoryOf)
        )
    }

    @Test
    fun `open album follows the song it was opened from when tags split it`() {
        val a = song("/m/Foo/a.mp3", "Foo")
        val b = song("/m/Foo/b.mp3", "Foo")
        val c = song("/m/Foo/c.mp3", "Foo")
        val songs = listOf(a, b, c)
        val openedKey = snapshot(songs).albums.single().key
        val indexed = snapshot(songs, mapOf(a to LocalTrackTags(albumArtist = "X"), b to LocalTrackTags(albumArtist = "Y")))

        // 原来的标识还在，但只剩下 c
        assertEquals(listOf(c), indexed.findAlbum(openedKey)?.songs)
        assertEquals(listOf(a), indexed.resolveAlbum(openedKey, a.stableKey())?.songs)
        // 点开的那首已经从曲库里移走时退回标识
        assertEquals(listOf(c), indexed.resolveAlbum(openedKey, "gone")?.songs)
        assertEquals(listOf(c), indexed.resolveAlbum(openedKey, null)?.songs)
        assertNull(indexed.resolveAlbum("gone", "gone"))
    }

    @Test
    fun `unknown album stays open when its first song gets an album`() {
        val a = song("/m/a.mp3", "")
        val b = song("/m/b.mp3", "")
        val openedKey = snapshot(listOf(a, b)).albums.single().key
        val edited = a.copy(album = "Foo")

        assertEquals(listOf(b), snapshot(listOf(edited, b)).resolveAlbum(openedKey, edited.stableKey())?.songs)
    }
}
