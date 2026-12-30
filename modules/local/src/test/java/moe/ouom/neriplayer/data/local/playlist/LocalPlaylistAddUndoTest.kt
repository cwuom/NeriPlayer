package moe.ouom.neriplayer.data.local.playlist

import com.google.gson.Gson
import java.io.File
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPlaylistAddUndoTest : LocalPlaylistRepositoryTestSupport() {
    private val syncStore = RecordingSyncMutationStore()
    private val otherDevice = SyncCausalToken(deviceId = "tablet", counter = 7L)

    @Test
    fun `undoing a new playlist that nobody touched deletes it everywhere`() = runTest {
        val repository = repository()
        val created = repository.createPlaylistWithSongs("Road trip", songs(1L, 2L))

        assertTrue(repository.undoCreatedPlaylist(created))

        assertEquals(setOf(FAVORITES, LOCAL_FILES), repository.playlists.value.map { it.id }.toSet())
        assertEquals(listOf(created.id), syncStore.applied.flatMap { it.deletedPlaylistIds })
    }

    @Test
    fun `songs added to the new playlist later survive the undo`() = runTest {
        val repository = repository()
        val created = repository.createPlaylistWithSongs("Road trip", songs(1L, 2L))
        repository.addSongsToPlaylist(created.id, songs(3L))

        assertTrue(repository.undoCreatedPlaylist(created))

        assertEquals("the later song is still there", listOf(3L), songIds(repository, created.id))
        assertEquals("other devices keep the playlist", emptyList<Long>(), syncStore.applied.flatMap { it.deletedPlaylistIds })
        assertEquals("only this batch is taken out on other devices", setOf(1L, 2L), deletions().map { it.songId }.toSet())
    }

    @Test
    fun `a new playlist that was renamed meanwhile is not deleted`() = runTest {
        val repository = repository()
        val created = repository.createPlaylistWithSongs("Road trip", songs(1L))
        repository.renamePlaylist(created.id, "Summer")

        assertTrue(repository.undoCreatedPlaylist(created))

        val renamed = repository.playlists.value.single { it.id == created.id }
        assertEquals("Summer", renamed.name)
        assertEquals(emptyList<SongItem>(), renamed.songs)
    }

    @Test
    fun `undoing a favorite keeps the favorite another device added on its own`() = runTest {
        val repository = repository()
        val added = repository.addSongsToPlaylistWithResult(FAVORITES, songs(1L, 2L)).addedSongs
        syncBringsOtherDevicesMark(repository, songId = 1L)

        assertTrue("song 2 was only a favorite here", repository.undoAddedSongs(FAVORITES, added))

        val left = repository.playlists.value.single { it.id == FAVORITES }.songs
        assertEquals(listOf(1L), left.map { it.id })
        assertEquals("only the other device's favorite is left", listOf(otherDevice), left.single().syncMembershipTokens)
        assertEquals(
            "the sync must not take the other device's favorite away",
            added.associate { it.id to it.syncMembershipTokens },
            deletions().associate { it.songId to it.removedMembershipTokens }
        )
    }

    @Test
    fun `nothing leaves the list when every song was also added by another device`() = runTest {
        val repository = repository()
        val added = repository.addSongsToPlaylistWithResult(FAVORITES, songs(1L)).addedSongs
        syncBringsOtherDevicesMark(repository, songId = 1L)

        assertFalse(repository.undoAddedSongs(FAVORITES, added))

        assertEquals(listOf(1L), songIds(repository, FAVORITES))
    }

    @Test
    fun `undo leaves a song alone that was taken out and favorited again in the meantime`() = runTest {
        val repository = repository()
        val added = repository.addSongsToPlaylistWithResult(FAVORITES, songs(1L, 2L)).addedSongs
        repository.removeSongsFromPlaylistByIdentity(FAVORITES, songs(1L))
        repository.addSongsToPlaylist(FAVORITES, songs(1L))

        assertTrue(repository.undoAddedSongs(FAVORITES, added))

        assertEquals(listOf(1L), songIds(repository, FAVORITES))
    }

    @Test
    fun `undoing an import leaves a file alone that was removed and imported again in the meantime`() = runTest {
        val repository = repository()
        val first = repository.addScannedSongsToLocalFilesPlaylistWithResult(listOf(localSong(1), localSong(2))).addedSongs
        repository.removeSongsFromPlaylistByIdentity(LOCAL_FILES, listOf(localSong(1)))
        assertEquals(1, repository.addScannedSongsToLocalFilesPlaylistAndCount(listOf(localSong(1))))

        assertTrue(repository.undoAddedSongs(LOCAL_FILES, first))

        assertEquals(listOf(1L), songIds(repository, LOCAL_FILES))
    }

    @Test
    fun `undoing the same songs a second time changes nothing and tells nobody`() = runTest {
        val repository = repository()
        val added = repository.addSongsToPlaylistWithResult(FAVORITES, songs(1L, 2L)).addedSongs
        assertTrue(repository.undoAddedSongs(FAVORITES, added))
        val after = repository.playlists.value
        val synced = syncStore.applied.size

        assertFalse(repository.undoAddedSongs(FAVORITES, added))

        assertEquals(after, repository.playlists.value)
        assertEquals("other devices hear of it once", synced, syncStore.applied.size)
    }

    @Test
    fun `a playlist that is already gone reports that nothing was undone`() = runTest {
        val repository = repository()
        val created = repository.createPlaylistWithSongs("Road trip", songs(1L))
        repository.deletePlaylist(created.id)

        assertFalse(repository.undoCreatedPlaylist(created))
        assertFalse(repository.undoAddedSongs(created.id, created.songs))
    }

    private suspend fun syncBringsOtherDevicesMark(repository: LocalPlaylistRepository, songId: Long) =
        repository.publishLockedForTest(
            repository.playlists.value.map { playlist ->
                playlist.copy(
                    songs = playlist.songs.map { song ->
                        if (song.id != songId) song
                        else song.copy(syncMembershipTokens = song.syncMembershipTokens.orEmpty() + otherDevice)
                    }.toMutableList()
                )
            }
        )

    private fun deletions() = syncStore.applied.flatMap { it.addedSongDeletions }

    private fun songIds(repository: LocalPlaylistRepository, playlistId: Long) =
        repository.playlists.value.single { it.id == playlistId }.songs.map(SongItem::id)

    private fun songs(vararg ids: Long) = ids.map { remoteNeteaseSong(id = it, name = "song-$it") }

    private fun repository() = LocalPlaylistRepository.createForTest(
        context = mockContext(),
        file = File(tempFolder.root, "add_undo.json"),
        storage = RecordingStorage(
            primary = Gson().toJson(
                listOf(
                    LocalPlaylist(id = FAVORITES, name = "Favorites", modifiedAt = 1L),
                    LocalPlaylist(id = LOCAL_FILES, name = "Local Files", modifiedAt = 1L)
                )
            )
        ),
        syncMutationStore = syncStore
    )

    private companion object {
        const val FAVORITES = FavoritesPlaylist.SYSTEM_ID
        const val LOCAL_FILES = LocalFilesPlaylist.SYSTEM_ID
    }
}
