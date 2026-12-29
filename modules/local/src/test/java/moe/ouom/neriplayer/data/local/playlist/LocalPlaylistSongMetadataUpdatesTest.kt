package moe.ouom.neriplayer.data.local.playlist

import com.google.gson.Gson
import java.io.File
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.editing.SongPositions
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.DISPLAY_ORDER_SONG_ORDER_VERSION
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPlaylistSongMetadataUpdatesTest : LocalPlaylistRepositoryTestSupport() {

    @Test
    fun `metadata updates rewrite matching songs and leave other playlists untouched`() = runTest {
        val storage = storageWith(playlist(1L, "Road trip", 11L, 12L), playlist(2L, "Gym", 21L))
        val repository = repository(storage)
        val (renamed, unchanged) = playlist(repository, 1L).songs
        val gym = playlist(repository, 2L)

        repository.applySongMetadataUpdates(
            listOf(
                SongMetadataUpdate(renamed, renamed.copy(name = "Night drive", coverUrl = "https://img.example/night.jpg")),
                SongMetadataUpdate(unchanged, unchanged)
            )
        )

        val road = playlist(repository, 1L)
        assertEquals(
            listOf(renamed.copy(name = "Night drive", coverUrl = "https://img.example/night.jpg"), unchanged),
            road.songs
        )
        assertEquals(gym, playlist(repository, 2L))
        assertEquals(listOf("Night drive", "song-12"), playlist(repository(storage), 1L).songs.map(SongItem::name))
    }

    @Test
    fun `metadata updates that change nothing are not persisted`() = runTest {
        val storage = storageWith(playlist(1L, "Road trip", 11L))
        val repository = repository(storage)
        val song = playlist(repository, 1L).songs.single()
        val commits = storage.commitCount

        repository.applySongMetadataUpdates(emptyList())
        repository.applySongMetadataUpdates(listOf(SongMetadataUpdate(song, song)))

        assertEquals(commits, storage.commitCount)
        assertEquals(listOf(song), playlist(repository, 1L).songs)
    }

    @Test
    fun `edits made while tags were being read survive the update`() = runTest {
        val repository = repository(storageWith(playlist(1L, "Road trip", 11L)))
        val beforeEdit = playlist(repository, 1L).songs.single()
        val edited = beforeEdit.copy(
            customName = "my title",
            customArtist = "my artist",
            userLyricOffsetMs = 250L,
            lyricSyncEdited = true,
            matchedLyric = "typed by hand"
        )
        repository.updateSongMetadata(beforeEdit, edited)

        repository.applySongMetadataUpdates(
            listOf(SongMetadataUpdate(beforeEdit, beforeEdit.copy(name = "new tag", matchedLyric = "embedded")))
        )

        val updated = playlist(repository, 1L).songs.single()
        assertEquals("new tag", updated.name)
        assertEquals("my title", updated.customName)
        assertEquals("my artist", updated.customArtist)
        assertEquals(250L, updated.userLyricOffsetMs)
        assertEquals("typed by hand", updated.matchedLyric)
    }

    @Test
    fun `lyrics restored while tags were being read stay restored`() = runTest {
        val saved = playlist(1L, "Road trip", 11L)
        saved.songs[0] = saved.songs[0].copy(matchedLyric = "original", lyricSyncEdited = false, lyricSyncRevision = 2L)
        val repository = repository(storageWith(saved))
        val beforeRestore = playlist(repository, 1L).songs.single()
            .copy(matchedLyric = "typed by hand", lyricSyncEdited = true, lyricSyncRevision = 1L)

        repository.applySongMetadataUpdates(
            listOf(SongMetadataUpdate(beforeRestore, beforeRestore.copy(name = "new tag")))
        )

        val updated = playlist(repository, 1L).songs.single()
        assertEquals("new tag", updated.name)
        assertEquals("original", updated.matchedLyric)
        assertEquals(false, updated.lyricSyncEdited)
    }

    @Test
    fun `songs edited together are stored once in every playlist that has them`() = runTest {
        val storage = storageWith(playlist(1L, "Road trip", 11L, 12L), playlist(2L, "Gym", 12L, 21L), playlist(3L, "Sleep", 31L))
        val repository = repository(storage)
        val before = repository.playlists.value.associateBy { it.id }
        val (first, second) = playlist(repository, 1L).songs
        val commits = storage.commitCount

        val elsewhere = remoteNeteaseSong(id = 99L)
        repository.updateSongsMetadata(
            listOf(first to first.copy(customName = "one"), elsewhere to elsewhere.copy(customName = "none"), second to second.copy(customName = "two")),
            triggerSync = true
        )

        assertEquals(commits + 1, storage.commitCount)
        val reopened = repository(storage)
        assertEquals(listOf("one", "two"), playlist(reopened, 1L).songs.map { it.customName })
        assertEquals(listOf("two", null), playlist(reopened, 2L).songs.map { it.customName })
        assertTrue(playlist(repository, 1L).modifiedAt > before.getValue(1L).modifiedAt)
        assertEquals(before[3L], playlist(repository, 3L))

        repository.updateSongsMetadata(listOf(elsewhere to elsewhere.copy(customName = "still none")), triggerSync = true)
        assertEquals("nothing to store", commits + 1, storage.commitCount)
    }

    @Test
    fun `an edit of the online copy keeps what was set on a scanned file of the song`() = runTest {
        val online = remoteNeteaseSong(id = 11L)
        val path = File(tempFolder.root, "11.mp3").absolutePath
        val saved = playlist(1L, "Road trip")
        saved.songs += online.copy(
            album = "Downloads", mediaUri = path, localFilePath = path, localFileName = "11.mp3", sourceStableKey = online.stableKey(),
            explicitLocalSourceReference = path, customName = "my title", customArtist = "my artist", customCoverUrl = "https://img.example/mine.jpg"
        )
        val repository = repository(storageWith(saved))
        fun details() = playlist(repository, 1L).songs.single().let { listOf(it.localFilePath, it.customName, it.customArtist, it.customCoverUrl, it.userLyricOffsetMs) }

        val shifted = online.copy(userLyricOffsetMs = 300L)
        repository.updateSongMetadata(online, shifted)
        assertEquals(listOf(path, "my title", "my artist", "https://img.example/mine.jpg", 300L), details())

        val renamed = shifted.copy(customName = "new title")
        repository.updateSongMetadata(shifted, renamed)
        assertEquals("only the title was edited", listOf(path, "new title", "my artist", "https://img.example/mine.jpg", 300L), details())

        repository.updateSongMetadata(renamed, renamed.copy(customName = null, userLyricOffsetMs = 0L))
        assertEquals("both were taken back", listOf(path, null, "my artist", "https://img.example/mine.jpg", 0L), details())
    }

    @Test
    fun `lyrics of a scanned file stay with their offset until the online copy gets new ones`() = runTest {
        val online = remoteNeteaseSong(id = 11L).copy(matchedLyric = "online", userLyricOffsetMs = 100L)
        val path = File(tempFolder.root, "11.mp3").absolutePath
        val saved = playlist(1L, "Road trip")
        saved.songs += online.copy(
            album = "Downloads", mediaUri = path, localFilePath = path, localFileName = "11.mp3", sourceStableKey = online.stableKey(),
            explicitLocalSourceReference = path, matchedLyric = "file", lyricSyncEdited = true, lyricSyncRevision = 5L, userLyricOffsetMs = 300L
        )
        val repository = repository(storageWith(saved))
        fun lyrics() = playlist(repository, 1L).songs.single().run { listOf(customArtist, matchedLyric, lyricSyncEdited, lyricSyncRevision, userLyricOffsetMs) }

        val credited = online.copy(customArtist = "new artist")
        repository.updateSongMetadata(online, credited)
        assertEquals("only the artist was edited", listOf("new artist", "file", true, 5L, 300L), lyrics())

        repository.updateSongMetadata(credited, credited.copy(matchedLyric = "edited", lyricSyncEdited = true, lyricSyncRevision = 6L))
        assertEquals("the offset belongs to the lyrics", listOf("new artist", "edited", true, 6L, 100L), lyrics())
    }

    @Test
    fun `a local file is found under its other name and a repeated song keeps its first place`() {
        val file = File(tempFolder.root, "song-1.mp3").absolutePath
        val songs = listOf(remoteNeteaseSong(id = 11L), localSong(1), remoteNeteaseSong(id = 11L))
        val positions = SongPositions(songs)

        assertEquals(0, positions.of(songs[2]))
        assertEquals(1, positions.of(localSong(1).copy(id = 500L, mediaUri = "file://$file")))
        assertNull(positions.of(remoteNeteaseSong(id = 12L)))
        assertNull(positions.of(localSong(2)))
    }

    private fun storageWith(vararg playlists: LocalPlaylist) =
        RecordingStorage(primary = Gson().toJson(playlists.toList()))

    private fun playlist(id: Long, name: String, vararg songIds: Long) = LocalPlaylist(
        id = id,
        name = name,
        songs = songIds.map { songId -> remoteNeteaseSong(id = songId, name = "song-$songId") }.toMutableList(),
        modifiedAt = 1_000L,
        songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
    )

    private fun playlist(repository: LocalPlaylistRepository, id: Long) =
        repository.playlists.value.first { it.id == id }

    private fun repository(storage: RecordingStorage) = LocalPlaylistRepository.createForTest(
        context = mockContext(),
        file = File(tempFolder.root, "metadata_updates.json"),
        storage = storage,
        syncMutationStore = RecordingSyncMutationStore()
    )
}
