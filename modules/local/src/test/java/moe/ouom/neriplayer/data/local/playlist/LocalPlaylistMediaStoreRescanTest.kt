package moe.ouom.neriplayer.data.local.playlist

import com.google.gson.Gson
import java.io.File
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.media.source.scannedMediaStoreFilesByPath
import moe.ouom.neriplayer.data.local.media.source.withRefreshedMediaStoreReference
import moe.ouom.neriplayer.data.local.playlist.editing.mediaStoreReferenceUpdates
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.playlist.DISPLAY_ORDER_SONG_ORDER_VERSION
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPlaylistMediaStoreRescanTest : LocalPlaylistRepositoryTestSupport() {
    private val old = "content://media/external/audio/media/17"
    private val fresh = "content://media/external/audio/media/91"

    @Test
    fun `rescanning the same file updates its address without losing edits or membership`() = runTest {
        val storage = storage()
        val repository = repository(storage)
        val selected = scanned(1, "one", old).copy(
            customName = "My title",
            customArtist = "My artist",
            matchedLyric = "Saved lyrics",
            userLyricOffsetMs = 250L
        )
        val before = repository.addScannedSongsToLocalFilesPlaylistWithResult(listOf(selected)).addedSongs.single()

        val result = repository.addScannedSongsToLocalFilesPlaylistWithResult(listOf(scanned(2, "one", fresh)))

        assertEquals(0, result.addedCount)
        val reopened = repository(storage)
        val after = requireNotNull(reopened.readFastPlaylist(LocalFilesPlaylist.SYSTEM_ID)).songs.single()
        assertEquals(before.copy(mediaUri = fresh, explicitLocalSourceReference = fresh), after)
        assertEquals(false, reopened.containsExplicitLocalFileReferenceCached(old))
        assertEquals(true, reopened.containsExplicitLocalFileReferenceCached(fresh))

        val repeated = reopened.addScannedSongsToLocalFilesPlaylistWithResult(listOf(scanned(2, "one", fresh)))
        assertEquals(0, repeated.addedCount)
        assertEquals(after, requireNotNull(repository(storage).readFastPlaylist(LocalFilesPlaylist.SYSTEM_ID)).songs.single())
    }

    @Test
    fun `the same local id keeps edits when the next scan only has file tags`() = runTest {
        val storage = storage()
        val repository = repository(storage)
        val first = scanned(1, "one", old).copy(
            customName = "My title", matchedLyric = "Edited", lyricSyncEdited = true, userLyricOffsetMs = 250L
        )
        repository.addScannedSongsToLocalFilesPlaylistWithResult(listOf(first))
        val scan = scanned(1, "one", old).copy(name = "Updated file tag")
        repository.addScannedSongsToLocalFilesPlaylistWithResult(listOf(scan))
        val after = requireNotNull(repository(storage).readFastPlaylist(LocalFilesPlaylist.SYSTEM_ID)).songs.single()
        assertEquals(scan.name, after.name)
        assertEquals(first.customName, after.customName)
        assertEquals(first.matchedLyric, after.matchedLyric)
        assertEquals(first.userLyricOffsetMs, after.userLyricOffsetMs)
    }

    @Test
    fun `a whole library can rotate ids but an incomplete rotation cannot steal a row`() {
        val original = (1..373).map { scanned(it, it.toString(), "content://media/external/audio/media/$it") }
        val rotation = original.mapIndexed { index, song ->
            song.copy(mediaUri = original[(index + 1) % original.size].mediaUri)
        }
        val complete = mediaStoreReferenceUpdates(original, scannedMediaStoreFilesByPath(rotation.reversed()))
        assertEquals(rotation, original.indices.map(complete::get))
        assertTrue(mediaStoreReferenceUpdates(original, scannedMediaStoreFilesByPath(rotation.dropLast(1))).isEmpty())
    }

    @Test
    fun `rescanning a playlist follows paths when two equally named files swap media IDs`() = runTest {
        val storage = storage()
        val repository = repository(storage)
        val first = scanned(1, "one", old)
        val second = scanned(2, "two", fresh)
        val created = repository.createPlaylistWithScannedSongs("Saved", listOf(first, second))

        val result = repository.addScannedSongsToPlaylistWithResult(
            created.id, listOf(second.copy(mediaUri = old), first.copy(mediaUri = fresh))
        )

        assertEquals(0, result.addedCount)
        val after = requireNotNull(repository(storage).readFastPlaylist(created.id)).songs
        assertEquals(created.songs.map { it.id }, after.map { it.id })
        assertEquals(fresh, after.single { it.localFilePath == first.localFilePath }.mediaUri)
        assertEquals(old, after.single { it.localFilePath == second.localFilePath }.mediaUri)
    }

    @Test
    fun `a partial rescan cannot transfer an occupied row to a different file`() = runTest {
        val storage = storage()
        val repository = repository(storage)
        val first = scanned(1, "one", old)
        val second = scanned(2, "two", fresh)
        val created = repository.createPlaylistWithScannedSongs("Saved", listOf(first, second))

        repository.addScannedSongsToPlaylistWithResult(created.id, listOf(first.copy(mediaUri = fresh)))

        assertEquals(created.songs, requireNotNull(repository(storage).readFastPlaylist(created.id)).songs)
    }

    @Test
    fun `background repair keeps unmarked local entries unmarked and leaves ordinary playlists alone`() = runTest {
        val storage = storage()
        val repository = repository(storage)
        val first = scanned(1, "one", old)
        val created = repository.createPlaylistWithScannedSongs("Saved", listOf(first))
        repository.addSongsToLocalFilesPlaylist(listOf(first))
        val before = requireNotNull(repository.readFastPlaylist(LocalFilesPlaylist.SYSTEM_ID)).songs.single()
        assertNull(before.explicitLocalSourceReference)

        val scanned = scannedMediaStoreFilesByPath(listOf(first.copy(mediaUri = fresh)))
        assertEquals(1, repository.refreshMediaStoreReferences(scanned))
        assertEquals(0, repository.refreshMediaStoreReferences(scanned))

        val reopened = repository(storage)
        val after = requireNotNull(reopened.readFastPlaylist(LocalFilesPlaylist.SYSTEM_ID)).songs.single()
        assertEquals(before.copy(mediaUri = fresh), after)
        assertEquals(created.songs, requireNotNull(reopened.readFastPlaylist(created.id)).songs)
    }

    @Test
    fun `only exact absolute paths and single audio items can refresh addresses`() {
        val current = scanned(1, "one", old)
        val replacement = scanned(2, "one", fresh)
        val otherVolume = replacement.copy(localFilePath = "/storage/1234-ABCD/Download/one/track.flac")
        assertNull(withRefreshedMediaStoreReference(current, otherVolume))
        assertNull(withRefreshedMediaStoreReference(current, scanned(2, "ONE", fresh)))
        for (path in listOf(null, "", "one/track.flac")) {
            val previous = current.copy(localFilePath = path)
            assertNull(withRefreshedMediaStoreReference(previous, replacement.copy(localFilePath = path)))
        }
        val invalid = listOf(
            null, "content://media/external/audio/media", "content://other/external/audio/media/42",
            "content://media/external/video/media/42", "content://media/fake/audio/media/42",
            "$fresh?x", "$fresh/1", "${fresh}999999999999999999"
        )
        for (reference in invalid) {
            assertNull(withRefreshedMediaStoreReference(current, replacement.copy(mediaUri = reference)))
            assertNull(withRefreshedMediaStoreReference(current.copy(mediaUri = reference), replacement))
        }
        assertNull(withRefreshedMediaStoreReference(current, current))
        assertTrue(scannedMediaStoreFilesByPath(listOf(current, replacement)).isEmpty())
    }

    @Test
    fun `device and removable volume item addresses support row changes`() {
        for (volume in listOf("external_primary", "abcd-1234", "3245abcd-1200-43bb-a00a-012345abcdef")) {
            val first = scanned(1, "one", "content://media/$volume/audio/media/1")
            val next = "content://media/$volume/audio/media/2"
            val updated = withRefreshedMediaStoreReference(first, first.copy(mediaUri = next))
            assertEquals(next, updated?.mediaUri)
        }
    }

    private fun scanned(id: Int, folder: String, uri: String) = localSong(id).copy(
        localFileName = "track.flac",
        localFilePath = "/storage/emulated/0/Download/$folder/track.flac",
        mediaUri = uri,
        channelId = "local",
        audioId = id.toString()
    )

    private fun storage() = RecordingStorage(primary = Gson().toJson(listOf(
        LocalPlaylist(
            LocalFilesPlaylist.SYSTEM_ID, "Local Files", mutableListOf(), 1_000L,
            songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
        )
    )))

    private fun repository(storage: RecordingStorage) = LocalPlaylistRepository.createForTest(
        context = mockContext(),
        file = File(tempFolder.root, "media_store_rescan.json"),
        storage = storage
    )
}
