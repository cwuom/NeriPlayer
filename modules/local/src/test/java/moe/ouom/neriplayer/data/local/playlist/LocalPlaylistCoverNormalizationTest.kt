package moe.ouom.neriplayer.data.local.playlist

import moe.ouom.neriplayer.data.local.playlist.editing.saveCoverMapping
import moe.ouom.neriplayer.data.local.playlist.persistence.normalizeRoomPrimaryPlaylists
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.sync.CoverUrlMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class LocalPlaylistCoverNormalizationTest : LocalPlaylistRepositoryTestSupport() {

    @Test
    fun `room primary local files playlists drop their custom cover`() {
        val context = mockContext()
        val localFiles = LocalPlaylist(
            id = LocalFilesPlaylist.SYSTEM_ID,
            name = "Local Files",
            customCoverUrl = "content://covers/local-files.jpg"
        )
        val roadTrip = LocalPlaylist(id = 5L, name = "Road trip", customCoverUrl = "content://covers/road-trip.jpg")
        val clean = listOf(localFiles.copy(customCoverUrl = null), roadTrip)

        assertEquals(clean, normalizeRoomPrimaryPlaylists(context, listOf(localFiles, roadTrip)))
        assertSame(clean, normalizeRoomPrimaryPlaylists(context, clean))
    }

    @Test
    fun `room primary favorites migrate legacy matched duplicates without touching ordinary playlists`() {
        val context = mockContext()
        val local = localSong(99).copy(matchedLyricSource = MusicPlatform.CLOUD_MUSIC, matchedSongId = "42")
        val songs = mutableListOf(remoteNeteaseSong(), local)
        val favorites = LocalPlaylist(
            id = FavoritesPlaylist.SYSTEM_ID, name = "Favorites", songs = songs,
            modifiedAt = 123L, customCoverUrl = NETWORK_COVER
        )
        val ordinary = LocalPlaylist(id = 5L, name = "Mix", songs = songs.toMutableList())

        val normalized = normalizeRoomPrimaryPlaylists(context, listOf(favorites, ordinary))

        assertEquals(listOf(local), normalized.first().songs)
        assertEquals(123L, normalized.first().modifiedAt)
        assertEquals(NETWORK_COVER, normalized.first().customCoverUrl)
        assertSame(ordinary, normalized.last())
        assertEquals(2, normalized.last().songs.size)
        assertSame(normalized, normalizeRoomPrimaryPlaylists(context, normalized))
    }

    @Test
    fun `local and custom cover paths are mapped to the network original they came from`() {
        val context = mockContext()
        val song = localSong(1)

        saveCoverMapping(context, song.copy(coverUrl = LOCAL_COVER, customCoverUrl = null, originalCoverUrl = NETWORK_COVER))
        saveCoverMapping(context, song.copy(coverUrl = null, customCoverUrl = CUSTOM_COVER, originalCoverUrl = NETWORK_COVER))
        saveCoverMapping(context, song.copy(coverUrl = UNMAPPED_COVER, customCoverUrl = UNMAPPED_COVER, originalCoverUrl = null))

        val mapper = CoverUrlMapper.getInstance(context)
        assertEquals(NETWORK_COVER, mapper.getNetworkUrl(LOCAL_COVER))
        assertEquals(NETWORK_COVER, mapper.getNetworkUrl(CUSTOM_COVER))
        assertEquals(UNMAPPED_COVER, mapper.getNetworkUrl(UNMAPPED_COVER))
    }

    private companion object {
        const val NETWORK_COVER = "https://p1.music.126.net/night-drive.jpg"
        const val LOCAL_COVER = "/storage/emulated/0/Music/Night Drive.jpg"
        const val CUSTOM_COVER = "/data/user/0/moe.ouom.neriplayer/files/custom_song_covers/1.jpg"
        const val UNMAPPED_COVER = "/storage/emulated/0/Music/unmapped.jpg"
    }
}
