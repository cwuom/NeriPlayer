package moe.ouom.neriplayer.data.local.playlist

import java.io.File
import java.io.IOException
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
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

    private fun songs(repository: LocalPlaylistRepository) = repository.playlists.value.single { it.id == 1L }.songs

    private fun repository(storage: RecordingStorage) = LocalPlaylistRepository.createForTest(
        context = mockContext(),
        file = File(tempFolder.root, "synced_update.json"),
        storage = storage,
        syncMutationStore = RecordingSyncMutationStore()
    )
}
