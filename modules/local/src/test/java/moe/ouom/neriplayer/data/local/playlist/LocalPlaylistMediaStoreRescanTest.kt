package moe.ouom.neriplayer.data.local.playlist

import com.google.gson.Gson
import java.io.File
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.media.source.mediaStoreRowKey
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

        val retagged = scanned(2, "one", fresh)
        val repeated = reopened.addScannedSongsToLocalFilesPlaylistWithResult(listOf(retagged))
        assertEquals(0, repeated.addedCount)
        val saved = requireNotNull(repository(storage).readFastPlaylist(LocalFilesPlaylist.SYSTEM_ID)).songs.single()
        assertEquals(after.copy(name = retagged.name, durationMs = retagged.durationMs), saved)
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
    fun `rescanning a content only entry keeps its edits even when the path becomes available`() = runTest {
        val storage = storage()
        val repository = repository(storage)
        val tags = scanned(1, "one", old).copy(localFilePath = null)
        val first = tags.copy(
            customName = "My title", customArtist = "My artist", customCoverUrl = "file:///my-cover.jpg",
            matchedLyric = "Edited", lyricSyncEdited = true, userLyricOffsetMs = 250L
        )
        repository.addScannedSongsToLocalFilesPlaylistWithResult(listOf(first))

        for (scan in listOf(tags.copy(name = "New tag"), scanned(2, "one", old))) {
            assertEquals(0, repository.addScannedSongsToLocalFilesPlaylistWithResult(listOf(scan)).addedCount)
            val saved = requireNotNull(repository(storage).readFastPlaylist(LocalFilesPlaylist.SYSTEM_ID)).songs.single()
            assertEquals(first.id, saved.id)
            assertEquals(first.audioId, saved.audioId)
            assertEquals(scan.localFilePath, saved.localFilePath)
            assertEquals(scan.name, saved.name)
            assertEquals(scan.durationMs, saved.durationMs)
            assertEquals(first.customName, saved.customName)
            assertEquals(first.customArtist, saved.customArtist)
            assertEquals(first.customCoverUrl, saved.customCoverUrl)
            assertEquals(first.matchedLyric, saved.matchedLyric)
            assertEquals(first.userLyricOffsetMs, saved.userLyricOffsetMs)
        }
        val reindexed = scanned(3, "one", fresh)
        assertEquals(0, repository.addScannedSongsToLocalFilesPlaylistWithResult(listOf(reindexed)).addedCount)
        val restored = requireNotNull(repository(storage).readFastPlaylist(LocalFilesPlaylist.SYSTEM_ID)).songs.single()
        assertEquals(first.id, restored.id)
        assertEquals(first.customName, restored.customName)
        assertEquals(fresh, restored.mediaUri)
    }

    @Test
    fun `rescanning with or without a sidecar keeps the source and edits but updates file tags`() = runTest {
        val storage = storage()
        val repository = repository(storage)
        val tags = scanned(1, "one", old)
        val identified = scanned(859470, "one", old).copy(channelId = "netease", sourceStableKey = "859470|netease|")
        val first = identified.copy(
            customName = "My title", customArtist = "My artist", customCoverUrl = "file:///my-cover.jpg",
            matchedLyric = "Edited", lyricSyncEdited = true, originalLyric = "Original", userLyricOffsetMs = 250L
        )
        val saved = repository.addScannedSongsToLocalFilesPlaylistWithResult(listOf(first)).addedSongs.single()
        for (scan in listOf(identified.copy(name = "New title"), tags.copy(name = "File title"))) {
            assertEquals(0, repository.addScannedSongsToLocalFilesPlaylistWithResult(listOf(scan)).addedCount)
            val after = requireNotNull(repository(storage).readFastPlaylist(LocalFilesPlaylist.SYSTEM_ID)).songs.single()
            assertEquals(saved.copy(name = scan.name, durationMs = scan.durationMs), after)
        }
    }

    @Test
    fun `a first sidecar match adopts the song identity without clearing app edits`() {
        val local = scanned(1, "one", old).copy(customName = "My title")
        val identified = scanned(859470, "one", old).copy(channelId = "netease", sourceStableKey = "859470|netease|")
        val index = SongMatchIndex(listOf(identified), true)
        assertEquals(identified.copy(customName = local.customName), index.firstMatch(local))
        val conflicting = identified.copy(sourceStableKey = "123|netease|")
        assertNull(index.firstMatch(conflicting))
        assertNull(withRefreshedMediaStoreReference(conflicting, identified.copy(mediaUri = fresh)))
    }

    @Test
    fun `a reused row without a readable path cannot replace an indexed file`() = runTest {
        val storage = storage()
        val repository = repository(storage)
        val first = scanned(1, "one", old).copy(customName = "My title")
        val saved = repository.addScannedSongsToLocalFilesPlaylistWithResult(listOf(first)).addedSongs.single()
        val other = scanned(2, "two", old).copy(localFilePath = null)
        assertEquals(0, repository.addScannedSongsToLocalFilesPlaylistWithResult(listOf(other)).addedCount)
        assertEquals(saved, requireNotNull(repository(storage).readFastPlaylist(LocalFilesPlaylist.SYSTEM_ID)).songs.single())
    }

    @Test
    fun `partial rescans respect primary and removable volume aliases without conflating cards`() {
        val first = scanned(1, "one", old)
        val primary = scanned(2, "two", fresh.replace("external", "external_primary"))
        val next = first.copy(mediaUri = fresh)
        val scanned = scannedMediaStoreFilesByPath(listOf(next))
        assertTrue(mediaStoreReferenceUpdates(listOf(first, primary), scanned).isEmpty())
        val unlocated = primary.copy(mediaUri = fresh, localFilePath = null)
        assertTrue(mediaStoreReferenceUpdates(listOf(first, unlocated), scanned).isEmpty())
        assertEquals(scanned, scannedMediaStoreFilesByPath(listOf(next, next.copy(mediaUri = primary.mediaUri))))
        assertNull(withRefreshedMediaStoreReference(first, next.copy(mediaUri = fresh.replace("external", "internal"))))
        val card = first.copy(localFilePath = "/storage/ABCD-1234/Music/one.flac")
        val other = primary.copy(
            mediaUri = fresh.replace("external", "abcd-1234"), localFilePath = "/storage/ABCD-1234/Music/two.flac"
        )
        val cardScan = scannedMediaStoreFilesByPath(listOf(card.copy(mediaUri = fresh)))
        assertTrue(mediaStoreReferenceUpdates(listOf(card, other), cardScan).isEmpty())
        val differentCard = other.copy(
            mediaUri = fresh.replace("external", "abcd-4567"), localFilePath = "/storage/ABCD-4567/Music/two.flac"
        )
        assertEquals(fresh, mediaStoreReferenceUpdates(listOf(card, differentCard), cardScan)[0]?.mediaUri)
        assertEquals(next, mediaStoreReferenceUpdates(listOf(first, other), scanned)[0])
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
    fun `only a known storage root can disambiguate aggregate audio rows`() {
        val item = scanned(1, "one", old)
        assertNull(item.copy(mediaUri = null).mediaStoreRowKey())
        assertNull(item.copy(mediaUri = "content://other/audio/17").mediaStoreRowKey())
        assertEquals("external/17", item.copy(localFilePath = null).mediaStoreRowKey())
        assertEquals("external/17", item.copy(localFilePath = "/music/one.flac").mediaStoreRowKey())
        assertEquals("external_primary/17", item.mediaStoreRowKey())
        assertEquals("abcd-1234/17", item.copy(localFilePath = "/storage/ABCD-1234/one.flac").mediaStoreRowKey())
        val known = item.copy(sourceStableKey = "123|netease|")
        val updated = requireNotNull(withRefreshedMediaStoreReference(known, item.copy(mediaUri = fresh)))
        assertEquals(known.sourceStableKey, updated.sourceStableKey)
        assertEquals(fresh, updated.mediaUri)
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
