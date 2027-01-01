package moe.ouom.neriplayer.data.local.playlist

import com.google.gson.Gson
import java.io.File
import java.io.IOException
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.editing.mergeSongMetadataForPersistence
import moe.ouom.neriplayer.data.local.playlist.editing.withInfoFrom
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPlaylistSyncedUpdateTest : LocalPlaylistRepositoryTestSupport() {
    private val present = remoteNeteaseSong(id = 11L, name = "song-11")
    private val incoming = remoteNeteaseSong(id = 12L, name = "song-12")

    @Test
    fun `songs from a source are handed over with their stored token before the playlist is written`() = runTest {
        val storage = RecordingStorage(primary = playlistJson(1L, "Mixed", listOf(present)))
        val repository = repository(storage)
        val commits = storage.commitCount
        var announced = emptyList<SongItem>()
        var commitsWhenAnnounced = -1

        val counts = repository.commitSyncedPlaylistUpdate(1L) { _, applySongs ->
            applySongs(listOf(present, incoming), emptyList()) { added ->
                announced = added
                commitsWhenAnnounced = storage.commitCount
            }
        }

        assertEquals(1 to 0, counts)
        assertEquals(commits, commitsWhenAnnounced)
        val stored = songs(repository).single { it.id == 12L }
        assertEquals(1, stored.syncMembershipTokens.orEmpty().size)
        assertEquals(listOf(stored.syncMembershipTokens), announced.map { it.syncMembershipTokens })
    }

    @Test
    fun `playlist stays as it was when the songs to add cannot be recorded first`() = runTest {
        val storage = RecordingStorage(primary = playlistJson(1L, "Mixed", listOf(present)))
        val repository = repository(storage)
        val commits = storage.commitCount

        val result = runCatching {
            repository.commitSyncedPlaylistUpdate(1L) { _, applySongs ->
                applySongs(listOf(incoming), emptyList()) { throw IOException("sync state write failed") }
            }
        }

        assertTrue(result.isFailure)
        assertEquals(commits, storage.commitCount)
        assertEquals(listOf(11L), songs(repository).map { it.id })
    }

    @Test
    fun `favorites fill missing translations from cache once without changing user edits`() = runTest {
        val members = mutableListOf(present.copy(customName = "Edited"), incoming.copy(subtitle = "Existing"))
        val favorites = LocalPlaylist(FavoritesPlaylist.SYSTEM_ID, "Favorites", members)
        val storage = RecordingStorage(primary = Gson().toJson(listOf(favorites)))
        val repo = repository(storage)
        fun current() = checkNotNull(FavoritesPlaylist.firstOrNull(repo.playlists.value))
        val original = current()
        val commits = storage.commitCount
        repo.fillMissingFavoriteSubtitles { ids ->
            assertEquals(setOf(11L), ids)
            mapOf(11L to "译名", 12L to "Other")
        }
        val expected = original.songs.map { if (it.id == 11L) it.copy(subtitle = "译名") else it }
        assertEquals(expected, current().songs)
        assertEquals(original.modifiedAt, current().modifiedAt)
        repo.fillMissingFavoriteSubtitles { error("Everything already has a subtitle") }
        assertEquals(commits + 1, storage.commitCount)
    }

    @Test
    fun `an older edit keeps the subtitle for the same song only`() {
        val song = present.copy(subtitle = "译名")
        val edit = present.copy(customName = "Edited", subtitle = " ")
        assertEquals("译名", mergeSongMetadataForPersistence(song, edit).subtitle)
        assertEquals("译名", song.withInfoFrom(edit).subtitle)
        assertEquals("New", song.withInfoFrom(edit.copy(subtitle = "New")).subtitle)
        assertEquals(null, mergeSongMetadataForPersistence(song, incoming).subtitle)
        assertEquals(null, song.withInfoFrom(incoming).subtitle)
        val file = present.copy(sourceStableKey = "11|netease|", localFilePath = "/music/track.mp3")
        assertEquals("译名", file.withInfoFrom(song).subtitle)
    }

    @Test
    fun `subtitle refresh writes existing songs without changing order or membership`() = runTest {
        val original = listOf(present.copy(customName = "Edited"), incoming.copy(subtitle = "Existing"))
        val playlist = LocalPlaylist(1L, "Mixed", original.toMutableList())
        val storage = RecordingStorage(primary = Gson().toJson(listOf(playlist)))
        val repository = repository(storage)
        val before = songs(repository).toList()
        assertEquals("Edited", before.first().customName)
        assertEquals("Existing", before.last().subtitle)
        val commits = storage.commitCount
        val subtitles = mapOf(present.stableKey() to "译名", incoming.stableKey() to "Other")
        val counts = repository.commitSyncedPlaylistUpdate(1L) { _, applySongs ->
            applySongs(emptyList(), emptyList(), subtitles) { error("No new members expected") }
        }
        assertEquals(0 to 0, counts)
        assertEquals(commits + 1, storage.commitCount)
        assertEquals(before.map { if (it.id == present.id) it.copy(subtitle = "译名") else it }, songs(repository))
    }

    private fun songs(repository: LocalPlaylistRepository) = repository.playlists.value.single { it.id == 1L }.songs

    private fun repository(storage: RecordingStorage) = LocalPlaylistRepository.createForTest(
        context = mockContext(),
        file = File(tempFolder.root, "synced_update.json"),
        storage = storage,
        syncMutationStore = RecordingSyncMutationStore()
    )
}
