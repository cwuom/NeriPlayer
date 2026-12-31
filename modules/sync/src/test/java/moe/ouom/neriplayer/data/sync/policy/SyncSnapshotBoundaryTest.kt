package moe.ouom.neriplayer.data.sync.policy

import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistSongDeletion
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlayDeletion
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.sync.playlist.normalizedForDisplayOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncSnapshotBoundaryTest {
    @Test
    fun `minimal identity accepts audio or media without a numeric id`() {
        for (text in listOf(null, "", " ")) {
            assertFalse(SyncSong(audioId = text, mediaUri = text).hasResolvableSyncIdentity())
            assertFalse(SyncRecentPlayDeletion(mediaUri = text).hasResolvableSyncIdentity())
            assertFalse(SyncPlaylistSongDeletion(mediaUri = text).hasResolvableSyncIdentity())
        }
        assertTrue(SyncSong(id = 1).hasResolvableSyncIdentity())
        assertTrue(SyncSong(audioId = "audio").hasResolvableSyncIdentity())
        assertTrue(SyncSong(mediaUri = "remote").hasResolvableSyncIdentity())
        assertTrue(SyncRecentPlayDeletion(songId = 1).hasResolvableSyncIdentity())
        assertTrue(SyncRecentPlayDeletion(mediaUri = "remote").hasResolvableSyncIdentity())
        assertTrue(SyncPlaylistSongDeletion(songId = 1).hasResolvableSyncIdentity())
        assertTrue(SyncPlaylistSongDeletion(mediaUri = "remote").hasResolvableSyncIdentity())
    }

    @Test
    fun `local URI schemes remain excluded from sync covers`() {
        for (value in listOf("/storage/a", "FILE:/tmp/a", "CONTENT://media/a", "ANDROID.RESOURCE://app/a")) {
            assertTrue(isLocalMediaUri(value))
            assertEquals(null, sanitizeCoverUrlForSync(value))
        }
        for (value in listOf(null, "", " ", "https://example.test/cover", "opaque")) assertFalse(isLocalMediaUri(value))
    }

    @Test
    fun `computer paths written by an old desktop are local files`() {
        for (value in listOf("local:D:\\Music\\a.flac", "LOCAL:/home/me/a.mp3", "C:\\a.mp3", "d:/music/a.mp3", "\\\\nas\\share\\a.mp3")) {
            assertTrue(value, isLocalMediaUri(value))
            assertEquals(null, sanitizeCoverUrlForSync(value))
        }
        for (value in listOf("C:", "c:song", "1:/a", "ab:/c", "ytmusic://video/a", "subsonic:1/a", "localhost/a")) assertFalse(value, isLocalMediaUri(value))
        assertTrue(describesLocalFile("0|Album|", 0, "Album", "C:\\a.flac"))
        assertFalse(describesLocalFile("7|netease|", 7, "netease", "https://audio"))
        val leaked = mapOf(
            "0|Album|local:D:\\a.flac" to "Album", "0|A|B|local:D:\\a.flac" to "A|B", "0|Album|local:/home/me/a|b.flac" to "Album",
            "0|A|B|local:/home/me/a|b.flac" to "A|B", "0|Album|local:/home/me/a|" to "Album"
        )
        for ((key, album) in leaked) assertTrue(key, describesLocalFile(key, 0, album, null))
        for (key in listOf("0|Album|local:D:\\a.flac", "0|Album|local:/home/me/a|b.flac")) assertTrue(key, describesLocalFile(key, 0, "renamed", null))
    }

    @Test
    fun `an online song only loses the computer path an old desktop gave it`() {
        val path = "D:\\cache\\1.m4a"
        val online = listOf(
            SyncSong(id = 1, album = "Album", channelId = "netease", mediaUri = path), SyncSong(id = 2, album = "Netease", mediaUri = path),
            SyncSong(album = "Bilibili|33", audioId = "44", mediaUri = "/home/me/a.m4a")
        )
        for (song in online) assertEquals(song.copy(mediaUri = null), song.withoutLocalPath())
        val files = listOf(
            SyncSong(id = 3, album = "Album", mediaUri = path), SyncSong(album = "NetEase Hits", mediaUri = path),
            SyncSong(id = 4, album = "Netease", channelId = "Local", mediaUri = path)
        )
        for (song in files) assertEquals(null, song.withoutLocalPath())
        val shared = SyncSong(id = 5, album = "Album", mediaUri = "https://example.test/audio")
        assertTrue(shared === shared.withoutLocalPath())
    }

    @Test
    fun `online songs of an album called local are not files`() {
        val online = mapOf(
            "42|local: Album|https://example.test/audio" to "local: Album", "42|local: Album|" to "local: Album",
            "42|A|local: B|https://example.test/audio" to "A|local: B", "42|A|local: B|" to "A|local: B", "42|AC|/DC|" to "AC|/DC"
        )
        for ((key, album) in online) {
            assertFalse(key, describesLocalFile(key, 42, album, "https://example.test/audio"))
            assertFalse(key, describesLocalFile(key, 42, album, null))
        }
        for (key in listOf("42|local: Album|https://example.test/audio", "42|local: Album|")) assertFalse(key, describesLocalFile(key, 42, "renamed", null))
    }

    @Test
    fun `legacy order migration uses snapshot time and preserves deletion timestamps`() {
        val songs = listOf(SyncSong(id = 1, addedAt = 0, legacyAddedAt = 7), SyncSong(id = 2, addedAt = 0))
        val playlist = SyncPlaylist(id = 7, songs = songs, modifiedAt = 0, songOrderVersion = 0)
        val migrated = playlist.normalizedForDisplayOrder()
        assertEquals(listOf(2L, 1L), migrated.songs.map { it.id })
        assertEquals(listOf(1L, 1L), migrated.songs.map { it.addedAt })
        assertEquals(listOf(0L, 7L), migrated.songs.map { it.legacyAddedAt })
        assertTrue(playlist.copy(songs = emptyList()).normalizedForDisplayOrder().songs.isEmpty())
        val anchored = playlist.copy(modifiedAt = 100, songs = songs.map { it.copy(addedAt = 50) }).normalizedForDisplayOrder()
        assertEquals(listOf(100L, 99L), anchored.songs.map { it.addedAt })
    }
}
