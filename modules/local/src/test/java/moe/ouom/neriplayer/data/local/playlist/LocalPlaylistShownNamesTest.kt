package moe.ouom.neriplayer.data.local.playlist

import java.io.File
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Test

/** 模组改过的歌名、歌手和封面只拿来显示，存进歌单的是原来的 */
class LocalPlaylistShownNamesTest : LocalPlaylistRepositoryTestSupport() {
    private val song by lazy {
        remoteNeteaseSong(id = 90_001L, name = "Song (Official Video)").copy(coverUrl = "https://a.test/1.jpg")
    }
    private val shown by lazy {
        song.copy(name = "Song", artist = "Singer", coverUrl = "https://b.test/2.jpg").also { SongLabels.remember(song, it) }
    }

    @Test
    fun `favorites and playlists keep the name the song came with`() = runTest {
        val repository = repository()
        repository.updatePlaylists(listOf(playlist(FavoritesPlaylist.SYSTEM_ID, "Favorites"), playlist(5L, "Mine")))

        repository.addToFavorites(shown)
        repository.addSongToPlaylist(5L, shown)
        repository.createPlaylistWithSongs("New", listOf(shown))

        assertEquals(3, repository.playlists.value.size)
        repository.playlists.value.forEach { assertOriginal(it.songs.single()) }
    }

    @Test
    fun `saving other changes of a shown song does not carry the shown name along`() = runTest {
        val repository = repository()
        repository.updatePlaylists(listOf(playlist(5L, "Mine", song)))

        repository.updateSongMetadata(shown, shown.copy(customName = "My name", originalName = shown.name))

        val saved = repository.playlists.value.single().songs.single()
        assertOriginal(saved)
        assertEquals("My name" to song.name, saved.customName to saved.originalName)
    }

    private fun assertOriginal(saved: SongItem) =
        assertEquals(listOf(song.name, song.artist, song.coverUrl), listOf(saved.name, saved.artist, saved.coverUrl))

    private fun playlist(id: Long, name: String, vararg songs: SongItem) = LocalPlaylist(id = id, name = name, songs = songs.toMutableList())

    private fun repository() = LocalPlaylistRepository.createForTest(
        context = mockContext(),
        file = File(tempFolder.root, "shown_names.json"),
        normalizePlaylists = { it },
        autoSyncEnabled = false
    )
}
