package moe.ouom.neriplayer.data.local.refresh

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import java.io.File
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.library.localTreeDirectory
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaCoverAccess
import moe.ouom.neriplayer.data.local.media.source.LocalMediaDownloadAccess
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepositoryTestSupport
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.local.LocalAudioImportResult
import moe.ouom.neriplayer.data.model.playlist.DISPLAY_ORDER_SONG_ORDER_VERSION
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongAddResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.spy
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class LocalLibraryRefresherTest : LocalPlaylistRepositoryTestSupport() {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val previousMediaAccess = LocalMediaHostAccess.replaceForTest(null)
    private val storage = FakeLibraryStorage()
    private val onDisk = LinkedHashMap<String?, MutableList<SongItem>>()
    private val managed = mutableSetOf<String>()
    private val scans = mutableListOf<String?>()
    private var scanFailure: Exception? = null
    private var scanCompletes = true
    private var failedCount = 0
    private var recheckDelay = Duration.ZERO
    private var duringScan: suspend () -> Unit = {}
    private val emptyLocalFiles = LocalPlaylist(
        id = LocalFilesPlaylist.SYSTEM_ID,
        name = "Local Files",
        songs = mutableListOf(),
        modifiedAt = 1_000L,
        songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
    )
    private val storeFile by lazy { File(tempFolder.root, "library.json") }
    private val refreshStore by lazy { spy(LocalLibraryRefreshStore(storeFile)) }
    private var repositoryLookups = 0
    private val repository by lazy {
        val file = File(tempFolder.root, "playlists.json")
        file.writeText(Gson().toJson(listOf(emptyLocalFiles)))
        LocalPlaylistRepository.createForTest(context = context, file = file)
    }
    private val refresher by lazy {
        LocalLibraryRefresher(
            context = context,
            playlists = {
                repositoryLookups++
                repository
            },
            store = refreshStore,
            storage = storage,
            sourceScan = LocalLibrarySourceScan { treeUri, selection ->
                scans += treeUri
                scanFailure?.let { throw it }
                duringScan()
                LocalAudioImportResult(
                    songs = selection.select(onDisk[treeUri].orEmpty()),
                    failedCount = failedCount,
                    completed = scanCompletes
                )
            },
            isManagedDownload = { it.localFilePath in managed },
            missingRecheckDelay = recheckDelay
        )
    }

    @Before
    fun bindMediaHost() {
        val downloads = mock(LocalMediaDownloadAccess::class.java)
        doReturn(emptyList<String>()).`when`(downloads).candidateFileNameTemplates(null)
        LocalMediaHostAccess.bind(downloads, mock(LocalMediaCoverAccess::class.java), CrashLogCleanup { false })
    }

    @After
    fun restoreMediaHost() {
        LocalMediaHostAccess.replaceForTest(previousMediaAccess)
    }

    private var diskDirectory = MUSIC

    private fun put(name: String, treeUri: String? = null, modifiedAtMs: Long = 1_000_000L): SongItem {
        val song = fileSong("$diskDirectory/$name.mp3", modifiedAtMs = modifiedAtMs)
        onDisk.getOrPut(treeUri) { mutableListOf() } += song
        storage.existingPaths += "$diskDirectory/$name.mp3"
        return song
    }

    private fun delete(name: String) {
        storage.existingPaths -= "$MUSIC/$name.mp3"
        onDisk.values.forEach { songs -> songs.removeAll { it.name == name } }
    }

    private suspend fun scanAndImport(vararg imported: SongItem, treeUri: String? = null) {
        importSongs(imported.toList(), treeUri) {
            repository.addScannedSongsToLocalFilesPlaylistWithResult(imported.toList())
        }
    }

    private suspend fun importSongs(
        songs: List<SongItem>,
        treeUri: String? = null,
        import: suspend () -> LocalPlaylistSongAddResult
    ) = refresher.importScan(treeUri?.let(Uri::parse), onDisk[treeUri].orEmpty().toList(), songs, import)

    private fun localFiles(): List<String> = songsOf(LocalFilesPlaylist.SYSTEM_ID)

    private fun songsOf(playlistId: Long): List<String> =
        repository.playlists.value.first { it.id == playlistId }.songs.map { it.name }

    @Test
    fun `twenty unchanged sources share one manifest read and skip per source playlist indexing`() = runTest {
        val sources = (1..20).map { source ->
            val tree = "content://tree/$source"
            storage.readableTrees += tree
            val songs = MutableList(5_000) { fileSong("$MUSIC/$source/$it.flac") }
            onDisk[tree] = songs
            LocalLibrarySource(tree, libraryFilesOf(songs))
        }
        refreshStore.write(LocalLibraryRefreshState(sources, storage.mountedVolumes()))
        repository.seedCachedPlaylistsForTest(listOf(emptyLocalFiles.copy(songs = onDisk.values.flatten().toMutableList())))

        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())

        assertEquals(sources.map { it.treeUri }, scans)
        verify(refreshStore, times(1)).read()
        assertEquals(2, repositoryLookups)
        assertEquals(100_000, localFiles().size)
    }

    @Test
    fun `a concurrent import and folder undo invalidate the scan baseline before commit`() = runTest {
        val tree = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        storage.readableTrees += tree
        diskDirectory = musicDirectory
        val kept = put("kept", tree)
        scanAndImport(kept, treeUri = tree)
        val excluded = put("excluded", tree)
        duringScan = {
            refresher.forgetFolder(musicDirectory)()
            scanAndImport(put("manual", tree), treeUri = tree)
        }

        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        duringScan = {}
        val state = LocalLibraryRefreshStore(storeFile).read()
        assertTrue(excluded.localFilePath in state.filesOf(tree))
        assertTrue(state.removedFolders.isEmpty())
        assertEquals(setOf("kept", "manual"), localFiles().toSet())
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
    }

    @Test
    fun `nothing is scanned before the user scans once`() = runTest {
        put("a")

        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())

        assertTrue(scans.isEmpty())
        assertFalse(storeFile.exists())
    }

    @Test
    fun `new files join the library and deleted files leave it`() = runTest {
        scanAndImport(put("a"), put("b"))
        put("c")
        delete("a")

        assertEquals(LocalLibraryRefreshResult(added = 1, removed = 1), refresher.refresh())

        assertEquals(listOf("c", "b"), localFiles())
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        assertEquals(listOf("c", "b"), localFiles())
    }

    @Test
    fun `songs the user left out or removed stay out`() = runTest {
        val kept = put("kept")
        val removed = put("removed")
        put("left out")
        scanAndImport(kept, removed)
        repository.removeSongsFromPlaylistByIdentity(LocalFilesPlaylist.SYSTEM_ID, listOf(removed))

        refresher.refresh()

        assertEquals(listOf("kept"), localFiles())
    }

    @Test
    fun `a deleted file that comes back is new again`() = runTest {
        scanAndImport(put("a"), put("b"))
        delete("a")
        refresher.refresh()
        assertEquals(listOf("b"), localFiles())

        put("a")
        refresher.refresh()

        assertEquals(listOf("a", "b"), localFiles())
    }

    @Test
    fun `unplugging the storage keeps entries and what the user left out`() = runTest {
        val kept = put("kept")
        put("left out")
        scanAndImport(kept)
        val files = onDisk.getValue(null).toList()
        onDisk.getValue(null).clear()
        storage.existingPaths.clear()
        storage.unmountedRoots += "/storage/emulated/0"

        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        assertEquals(listOf("kept"), localFiles())

        storage.unmountedRoots.clear()
        onDisk.getValue(null) += files
        storage.existingPaths += files.map { it.localFilePath.orEmpty() }
        refresher.refresh()
        assertEquals(listOf("kept"), localFiles())
    }

    @Test
    fun `user playlists keep songs whose file is gone`() = runTest {
        val song = put("a")
        scanAndImport(song)
        val playlist = repository.createPlaylistWithSongs("mine", listOf(song))
        delete("a")

        refresher.refresh()

        assertTrue(localFiles().isEmpty())
        assertEquals(listOf("a"), songsOf(playlist.id))
    }

    @Test
    fun `the app's own downloads are neither added nor removed`() = runTest {
        scanAndImport(put("a"), put("old download"))
        managed += listOf("$MUSIC/old download.mp3", "$MUSIC/new download.mp3")
        put("new download")
        delete("old download")

        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())

        assertEquals(setOf("a", "old download"), localFiles().toSet())
    }

    @Test
    fun `a file rewritten while being checked is kept`() = runTest {
        scanAndImport(put("a"))
        onDisk.getValue(null).clear()
        storage.existingPaths.clear()
        var checks = 0
        storage.onExists = { path -> if (++checks == 2) storage.existingPaths += path }

        refresher.refresh()

        assertEquals(listOf("a"), localFiles())
    }

    @Test
    fun `sources without permission are skipped and nothing is removed`() = runTest {
        scanAndImport(put("a"))
        storage.audioReadable = false
        delete("a")

        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())

        assertTrue(scans.isEmpty())
        assertEquals(listOf("a"), localFiles())
    }

    @Test
    fun `granted folders refresh alongside the device scan`() = runTest {
        val tree = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        scanAndImport(put("device"))
        scanAndImport(put("folder", treeUri = tree), treeUri = tree)
        put("shared")
        put("shared", treeUri = tree)
        put("folder only", treeUri = tree)

        refresher.refresh()
        assertEquals(listOf(null), scans)
        assertEquals(setOf("device", "folder", "shared"), localFiles().toSet())

        storage.readableTrees += tree
        assertEquals(LocalLibraryRefreshResult(added = 1), refresher.refresh())
        assertEquals(listOf(null, null, tree), scans)
        assertEquals(setOf("device", "folder", "shared", "folder only"), localFiles().toSet())
        assertEquals(4, localFiles().size)
    }

    @Test
    fun `an unfinished or failed scan is retried without losing new files`() = runTest {
        scanAndImport(put("a"))
        put("b")
        scanCompletes = false
        refresher.refresh()
        scanCompletes = true
        scanFailure = IOException("provider died")
        refresher.refresh()
        assertEquals(listOf("a"), localFiles())

        scanFailure = null
        assertEquals(1, refresher.refresh().added)
        assertEquals(setOf("a", "b"), localFiles().toSet())
    }

    @Test
    fun `a partial or failed scan cannot evict songs from an unavailable source`() = runTest {
        val tree = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        storage.readableTrees += tree
        scanAndImport(put("device"))
        scanAndImport(put("folder", tree), treeUri = tree)
        delete("folder")
        duringScan = { scanCompletes = scans.last() != tree }

        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        assertEquals(setOf("device", "folder"), localFiles().toSet())

        scanFailure = IOException("provider died")
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        assertEquals(setOf("device", "folder"), localFiles().toSet())

        scanFailure = null
        duringScan = {}
        scanCompletes = true
        assertEquals(LocalLibraryRefreshResult(removed = 1), refresher.refresh())
        assertEquals(listOf("device"), localFiles())
    }

    @Test
    fun `a rebuilt media store repairs unchanged files even after another scan recorded the new numbers`() = runTest {
        val old = fileSong("$MUSIC/song.flac", mediaUri = mediaStoreUri(1))
            .copy(customName = "mine", userLyricOffsetMs = 250L)
        val other = fileSong("$MUSIC/other.flac", mediaUri = mediaStoreUri(2))
        onDisk[null] = mutableListOf(old, other)
        scanAndImport(old, other)
        val before = repository.playlists.value.first { it.id == LocalFilesPlaylist.SYSTEM_ID }.songs.toList()
        onDisk[null] = mutableListOf(
            fileSong("$MUSIC/song.flac", mediaUri = mediaStoreUri(3)),
            fileSong("$MUSIC/other.flac", mediaUri = mediaStoreUri(4))
        )
        importSongs(emptyList()) { LocalPlaylistSongAddResult(emptyList()) }
        storage.contents[mediaStoreUri(3)] = LocalLibraryFileState.PRESENT
        storage.contents[mediaStoreUri(4)] = LocalLibraryFileState.PRESENT

        val result = refresher.refresh()

        val restored = LocalPlaylistRepository.createForTest(context, File(tempFolder.root, "playlists.json"))
        val songs = restored.playlists.value.first { it.id == LocalFilesPlaylist.SYSTEM_ID }.songs
        assertEquals(before.map { entry ->
            val newUri = if (entry.localFilePath == old.localFilePath) mediaStoreUri(3) else mediaStoreUri(4)
            entry.copy(mediaUri = newUri, explicitLocalSourceReference = newUri)
        }, songs)
        assertEquals(LocalLibraryRefreshResult(updated = 2), result)
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
    }

    @Test
    fun `an unreadable replacement row is retried even while the raw file opens`() = runTest {
        val old = fileSong("$MUSIC/song.flac", mediaUri = mediaStoreUri(1))
        onDisk[null] = mutableListOf(old)
        scanAndImport(old)
        storage.existingPaths += "$MUSIC/song.flac"
        onDisk[null] = mutableListOf(old.copy(mediaUri = mediaStoreUri(2)))
        storage.contents[mediaStoreUri(2)] = LocalLibraryFileState.UNKNOWN
        fun savedUri() = repository.playlists.value.first { it.id == LocalFilesPlaylist.SYSTEM_ID }.songs.single().mediaUri

        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        assertEquals(mediaStoreUri(1), savedUri())

        storage.contents[mediaStoreUri(2)] = LocalLibraryFileState.PRESENT
        assertEquals(LocalLibraryRefreshResult(updated = 1), refresher.refresh())
        assertEquals(mediaStoreUri(2), savedUri())
    }

    @Test
    fun `a reused number on another path cannot move a song that was just seen`() = runTest {
        val old = fileSong("$MUSIC/song.flac", mediaUri = mediaStoreUri(1)).copy(customName = "mine")
        onDisk[null] = mutableListOf(old)
        scanAndImport(old)
        onDisk[null] = mutableListOf(
            old.copy(mediaUri = mediaStoreUri(2)),
            fileSong("$MUSIC/new.flac", mediaUri = mediaStoreUri(1), modifiedAtMs = 4_000_000L)
        )
        storage.contents[mediaStoreUri(1)] = LocalLibraryFileState.PRESENT
        storage.contents[mediaStoreUri(2)] = LocalLibraryFileState.UNKNOWN

        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        val original = repository.playlists.value.first { it.id == LocalFilesPlaylist.SYSTEM_ID }.songs.single()
        assertEquals(old.localFilePath, original.localFilePath)

        storage.contents[mediaStoreUri(2)] = LocalLibraryFileState.PRESENT

        assertEquals(LocalLibraryRefreshResult(added = 1, updated = 1), refresher.refresh())

        val songs = repository.playlists.value.first { it.id == LocalFilesPlaylist.SYSTEM_ID }.songs
        val kept = songs.single { it.customName == "mine" }
        assertEquals(old.localFilePath, kept.localFilePath)
        assertEquals(mediaStoreUri(2), kept.mediaUri)
        assertEquals("$MUSIC/new.flac", songs.single { it.mediaUri == mediaStoreUri(1) }.localFilePath)
    }

    @Test
    fun `a completed reindex survives interruption before the new files are committed`() = runTest {
        val old = fileSong("$MUSIC/old.flac", mediaUri = mediaStoreUri(1))
        onDisk[null] = mutableListOf(old)
        scanAndImport(old)
        val replacement = old.copy(mediaUri = mediaStoreUri(2))
        val fresh = fileSong("$MUSIC/new.flac", mediaUri = mediaStoreUri(1))
        onDisk[null] = mutableListOf(replacement, fresh)
        storage.contents[mediaStoreUri(2)] = LocalLibraryFileState.PRESENT
        storage.contents[mediaStoreUri(1)] = LocalLibraryFileState.PRESENT
        val interrupted = LocalLibraryRefresher(
            context = context,
            playlists = { repository },
            store = LocalLibraryRefreshStore(storeFile),
            storage = storage,
            sourceScan = LocalLibrarySourceScan { _, selection ->
                LocalAudioImportResult(selection.select(onDisk.getValue(null)), failedCount = 0, completed = true)
            },
            isManagedDownload = { throw IOException("interrupted before adding the new file") },
            missingRecheckDelay = Duration.ZERO
        )
        interrupted.refresh()
        val persisted = repository.playlists.value.first { it.id == LocalFilesPlaylist.SYSTEM_ID }.songs.single()
        assertEquals(replacement.mediaUri, persisted.mediaUri)

        assertEquals(1, refresher.refresh().added)
        assertEquals(setOf("old", "new"), localFiles().toSet())
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
    }

    @Test
    fun `a different recording on the old number does not inherit edits and waits for missing checks`() = runTest {
        val path = "$MUSIC/old.flac"
        val old = fileSong(path, mediaUri = mediaStoreUri(1)).copy(customName = "mine")
        onDisk[null] = mutableListOf(old)
        scanAndImport(old)
        val fresh = fileSong("$MUSIC/new.flac", mediaUri = mediaStoreUri(1), modifiedAtMs = 4_000_000L)
            .copy(durationMs = 300_000L)
        onDisk[null] = mutableListOf(fresh)
        storage.existingPaths += requireNotNull(fresh.localFilePath)
        storage.contents[mediaStoreUri(1)] = LocalLibraryFileState.UNKNOWN
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        storage.contents[mediaStoreUri(1)] = LocalLibraryFileState.PRESENT
        failedCount = 1
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        failedCount = 0
        storage.pathsTrusted = false
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        storage.pathsTrusted = true
        var checks = 0
        storage.onExists = { if (it == path && ++checks == 2) storage.existingPaths += path }

        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        assertEquals(listOf("old"), localFiles())
        storage.existingPaths -= path
        assertEquals(1, refresher.refresh().removed)
        refresher.refresh()
        val saved = repository.playlists.value.first { it.id == LocalFilesPlaylist.SYSTEM_ID }.songs.single()
        assertEquals(fresh.localFilePath, saved.localFilePath)
        assertNull(saved.customName)
    }

    @Test
    fun `a different volume alias for a readable row still allows tag refresh`() = runTest {
        val old = fileSong("$MUSIC/song.flac", mediaUri = mediaStoreUri(1))
        onDisk[null] = mutableListOf(old)
        scanAndImport(old)
        val alias = "content://media/external_primary/audio/media/1"
        onDisk[null] = mutableListOf(old.copy(mediaUri = alias, sourceModifiedAtMs = 4_000_000L))
        storage.contents[mediaStoreUri(1)] = LocalLibraryFileState.PRESENT
        storage.contents[alias] = LocalLibraryFileState.PRESENT

        assertEquals(LocalLibraryRefreshResult(updated = 1), refresher.refresh())
        val kept = repository.playlists.value.first { it.id == LocalFilesPlaylist.SYSTEM_ID }.songs.single()
        assertEquals(mediaStoreUri(1), kept.mediaUri)
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
    }

    @Test
    fun `partial scans and inconclusive old paths cannot move user edits to a reused number`() = runTest {
        val path = "$MUSIC/old.flac"
        val old = fileSong(path, mediaUri = mediaStoreUri(1)).copy(customName = "mine")
        val other = fileSong("$MUSIC/other.flac", mediaUri = mediaStoreUri(1))
        onDisk[null] = mutableListOf(old)
        scanAndImport(old)
        onDisk[null] = mutableListOf(other)
        storage.contents[mediaStoreUri(1)] = LocalLibraryFileState.PRESENT
        storage.existingPaths += requireNotNull(other.localFilePath)

        failedCount = 1
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        failedCount = 0
        duringScan = { storage.audioReadable = false }
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        duringScan = {}
        storage.audioReadable = true
        storage.existingPaths += path
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        storage.existingPaths -= path
        storage.pathsTrusted = false
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        assertEquals(listOf("old"), localFiles())

        storage.pathsTrusted = true
        assertEquals(LocalLibraryRefreshResult(updated = 1), refresher.refresh())
        assertEquals(listOf("other"), localFiles())
    }

    @Test
    fun `a reassigned number only releases its old owner after a complete scan and two missing path checks`() = runTest {
        val kept = fileSong("$MUSIC/kept.flac", mediaUri = mediaStoreUri(1)).copy(customName = "mine")
        val gonePath = "$MUSIC/gone.flac"
        val gone = fileSong(gonePath, mediaUri = mediaStoreUri(2))
        onDisk[null] = mutableListOf(kept, gone)
        scanAndImport(kept, gone)
        onDisk[null] = mutableListOf(kept.copy(mediaUri = mediaStoreUri(2)))
        storage.contents[mediaStoreUri(2)] = LocalLibraryFileState.PRESENT
        storage.existingPaths += requireNotNull(kept.localFilePath)

        failedCount = 1
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        failedCount = 0
        storage.pathsTrusted = false
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        storage.pathsTrusted = true
        var checks = 0
        storage.onExists = { if (it == gonePath && ++checks == 2) storage.existingPaths += gonePath }
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        assertEquals(setOf("kept", "gone"), localFiles().toSet())

        storage.existingPaths -= gonePath
        assertEquals(1, refresher.refresh().removed)
        refresher.refresh()
        val saved = repository.playlists.value.first { it.id == LocalFilesPlaylist.SYSTEM_ID }.songs.single()
        assertEquals("mine", saved.customName)
        assertEquals(mediaStoreUri(2), saved.mediaUri)
        assertEquals(mediaStoreUri(2), saved.explicitLocalSourceReference)
    }

    @Test
    fun `a reassigned number also releases its old owner stored under the volume alias`() = runTest {
        val kept = fileSong("$MUSIC/kept.flac", mediaUri = mediaStoreUri(1))
        val alias = "content://media/external_primary/audio/media/2"
        val gone = fileSong("$MUSIC/gone.flac", mediaUri = alias)
        onDisk[null] = mutableListOf(kept, gone)
        scanAndImport(kept, gone)
        onDisk[null] = mutableListOf(kept.copy(mediaUri = mediaStoreUri(2)))
        storage.contents[mediaStoreUri(2)] = LocalLibraryFileState.PRESENT
        storage.contents[alias] = LocalLibraryFileState.PRESENT
        storage.existingPaths += requireNotNull(kept.localFilePath)

        assertEquals(1, refresher.refresh().removed)
        assertEquals(1, refresher.refresh().updated)
        val saved = repository.playlists.value.first { it.id == LocalFilesPlaylist.SYSTEM_ID }.songs.single()
        assertEquals(mediaStoreUri(2), saved.mediaUri)
    }

    @Test
    fun `a blocked reindex retries after interruption between forgetting and removing the old owner`() = runTest {
        val kept = fileSong("$MUSIC/kept.flac", mediaUri = mediaStoreUri(1))
        val gone = fileSong("$MUSIC/gone.flac", mediaUri = mediaStoreUri(2))
        onDisk[null] = mutableListOf(kept, gone)
        scanAndImport(kept, gone)
        onDisk[null] = mutableListOf(kept.copy(mediaUri = mediaStoreUri(2)))
        storage.contents[mediaStoreUri(2)] = LocalLibraryFileState.PRESENT
        storage.existingPaths += requireNotNull(kept.localFilePath)
        refreshStore.write(refreshStore.read().withoutFiles(libraryKeysOf(gone).toSet()))

        failedCount = 1
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        failedCount = 0
        var checks = 0
        storage.onExists = { if (it == gone.localFilePath) checks++ }
        assertEquals(1, refresher.refresh().removed)
        assertEquals(2, checks)
        assertEquals(1, refresher.refresh().updated)
        assertEquals(listOf("kept"), localFiles())
    }

    @Test
    fun `a reused row with an interrupted removal admits the new recording without inheriting edits`() = runTest {
        val old = fileSong("$MUSIC/old.flac", mediaUri = mediaStoreUri(1)).copy(customName = "mine")
        onDisk[null] = mutableListOf(old)
        scanAndImport(old)
        val fresh = fileSong("$MUSIC/new.flac", mediaUri = mediaStoreUri(1), modifiedAtMs = 4_000_000L)
            .copy(durationMs = 300_000L)
        onDisk[null] = mutableListOf(fresh)
        storage.contents[mediaStoreUri(1)] = LocalLibraryFileState.PRESENT
        storage.existingPaths += requireNotNull(fresh.localFilePath)
        refreshStore.write(refreshStore.read().withoutFiles(libraryKeysOf(old).toSet()))

        storage.pathsTrusted = false
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        storage.pathsTrusted = true
        assertEquals(1, refresher.refresh().removed)
        assertEquals(1, refresher.refresh().added)
        val saved = repository.playlists.value.first { it.id == LocalFilesPlaylist.SYSTEM_ID }.songs.single()
        assertEquals(fresh.localFilePath, saved.localFilePath)
        assertNull(saved.customName)
    }

    @Test
    fun `a missing path key alone never proves a removal was interrupted or a song was renamed`() = runTest {
        val old = fileSong("$MUSIC/old.flac", mediaUri = mediaStoreUri(1))
        onDisk[null] = mutableListOf(old)
        scanAndImport(old)
        val fresh = fileSong("$MUSIC/new.flac", mediaUri = mediaStoreUri(1), modifiedAtMs = 4_000_000L)
        onDisk[null] = mutableListOf(fresh.copy(durationMs = 300_000L))
        storage.contents[mediaStoreUri(1)] = LocalLibraryFileState.PRESENT
        storage.existingPaths += requireNotNull(fresh.localFilePath)
        refreshStore.write(refreshStore.read().withoutFiles(setOf(requireNotNull(old.localFilePath))))
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())

        refreshStore.write(refreshStore.read().withoutFiles(libraryKeysOf(old).toSet()))
        onDisk[null] = mutableListOf(fresh)
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        assertEquals(listOf("old"), localFiles())
    }

    @Test
    fun `moved files keep their place and the user's edits`() = runTest {
        val old = fileSong("$MUSIC/old.mp3", mediaUri = mediaStoreUri(1)).copy(customName = "mine")
        onDisk[null] = mutableListOf(old)
        scanAndImport(old)
        onDisk[null] = mutableListOf(fileSong("$MUSIC/new.mp3", mediaUri = mediaStoreUri(1)))
        storage.contents[mediaStoreUri(1)] = LocalLibraryFileState.PRESENT
        storage.existingPaths += "$MUSIC/new.mp3"

        assertEquals(LocalLibraryRefreshResult(updated = 1), refresher.refresh())

        val entry = repository.playlists.value.first { it.id == LocalFilesPlaylist.SYSTEM_ID }.songs.single()
        assertEquals("$MUSIC/new.mp3", entry.localFilePath)
        assertEquals("mine", entry.customName)
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
    }

    @Test
    fun `retagged files are read again once`() = runTest {
        scanAndImport(put("a"))
        onDisk.getValue(null).clear()
        put("a", modifiedAtMs = 5_000_000L)

        assertEquals(LocalLibraryRefreshResult(updated = 1), refresher.refresh())
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
    }

    @Test
    fun `a retagged file that cannot be opened keeps its entry and is tried again`() = runTest {
        scanAndImport(put("a").copy(name = "real title"))
        onDisk.getValue(null).clear()
        put("a", modifiedAtMs = 5_000_000L)
        storage.lockedPaths += "$MUSIC/a.mp3"

        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        assertEquals(listOf("real title"), localFiles())

        storage.lockedPaths.clear()
        assertEquals(LocalLibraryRefreshResult(updated = 1), refresher.refresh())
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
    }

    @Test
    fun `tags changed before another import are still read`() = runTest {
        scanAndImport(put("a"))
        onDisk.getValue(null).clear()
        put("a", modifiedAtMs = 5_000_000L)
        scanAndImport(put("b"))

        assertEquals(LocalLibraryRefreshResult(updated = 1), refresher.refresh())
    }

    @Test
    fun `a left out file that leaves and comes back stays out`() = runTest {
        val kept = put("kept")
        put("left out")
        scanAndImport(kept)
        delete("left out")
        refresher.refresh()
        put("left out")

        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        assertEquals(listOf("kept"), localFiles())
    }

    @Test
    fun `a song removed from one source is not brought back by an overlapping one`() = runTest {
        val tree = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        scanAndImport(put("device"))
        scanAndImport(put("folder", treeUri = tree), treeUri = tree)
        val shared = put("shared")
        put("shared", treeUri = tree)
        refresher.refresh()
        repository.removeSongsFromPlaylistByIdentity(LocalFilesPlaylist.SYSTEM_ID, listOf(shared))

        storage.readableTrees += tree
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())

        assertEquals(setOf("device", "folder"), localFiles().toSet())
    }

    @Test
    fun `turning the refresh off midway does not forget what it already added`() = runTest {
        recheckDelay = 1.hours
        scanAndImport(put("a"))
        delete("a")
        val added = put("b")
        val running = launch { refresher.refresh() }
        repository.playlists.first { playlists -> playlists.any { it.songs.any { song -> song.name == "b" } } }
        running.cancelAndJoin()
        repository.removeSongsFromPlaylistByIdentity(LocalFilesPlaylist.SYSTEM_ID, listOf(added))

        val state = LocalLibraryRefreshStore(storeFile).read()
        assertTrue(added.localFilePath in state.knownFiles(null))
        assertEquals(listOf("a"), localFiles())
    }

    @Test
    fun `songs whose import failed are picked up by the next refresh`() = runTest {
        val selected = put("selected")
        put("left out")

        val failure = runCatching { importSongs(listOf(selected)) { throw IOException("disk full") } }
        assertTrue(failure.exceptionOrNull() is IOException)

        assertEquals(LocalLibraryRefreshResult(added = 1), refresher.refresh())
        assertEquals(listOf("selected"), localFiles())
    }

    @Test
    fun `nothing is imported when the left out songs cannot be recorded`() = runTest {
        val selected = put("selected")
        storeFile.mkdirs()
        File(storeFile, "blocker").writeText("in the way")
        var imports = 0

        val failure = runCatching {
            importSongs(listOf(selected)) { LocalPlaylistSongAddResult(emptyList()).also { imports++ } }
        }

        assertTrue(failure.isFailure)
        assertEquals(0, imports)
    }

    @Test
    fun `an import survives losing the record of what it added`() = runTest {
        val selected = put("selected")
        put("left out")

        importSongs(listOf(selected)) {
            val added = repository.addScannedSongsToLocalFilesPlaylistWithResult(listOf(selected))
            storeFile.delete()
            storeFile.mkdirs()
            File(storeFile, "blocker").writeText("in the way")
            added
        }

        assertEquals(listOf("selected"), localFiles())
    }

    @Test
    fun `songs the user left out or removed stay out after being renamed`() = runTest {
        fun indexed(name: String, id: Int) = fileSong("$MUSIC/$name.mp3", mediaUri = mediaStoreUri(id))
        val kept = indexed("kept", 1)
        val removed = indexed("removed", 2)
        listOf(1, 2, 3).forEach { storage.contents[mediaStoreUri(it)] = LocalLibraryFileState.PRESENT }
        onDisk[null] = mutableListOf(kept, removed, indexed("left out", 3))
        scanAndImport(kept, removed)
        repository.removeSongsFromPlaylistByIdentity(LocalFilesPlaylist.SYSTEM_ID, listOf(removed))

        onDisk[null] = mutableListOf(kept, indexed("removed 2", 2), indexed("left out 2", 3))

        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        assertEquals(listOf("kept"), localFiles())
    }

    @Test
    fun `a file that moves back and forth is followed`() = runTest {
        val here = fileSong("$MUSIC/here.mp3", mediaUri = mediaStoreUri(1))
        val there = fileSong("$MUSIC/there.mp3", mediaUri = mediaStoreUri(1))
        storage.contents[mediaStoreUri(1)] = LocalLibraryFileState.PRESENT
        onDisk[null] = mutableListOf(here)
        scanAndImport(here)

        onDisk[null] = mutableListOf(there)
        assertEquals(LocalLibraryRefreshResult(updated = 1), refresher.refresh())
        assertFalse(here.localFilePath in LocalLibraryRefreshStore(storeFile).read().knownFiles(null))
        onDisk[null] = mutableListOf(here)
        assertEquals(LocalLibraryRefreshResult(updated = 1), refresher.refresh())

        assertEquals(listOf("here"), localFiles())
    }

    @Test
    fun `an import can be recorded while a refresh is waiting`() = runTest {
        recheckDelay = 1.hours
        scanAndImport(put("a"))
        delete("a")
        val running = launch { refresher.refresh() }
        repository.playlists.first()

        val leftOut = put("left out")
        importSongs(emptyList()) { LocalPlaylistSongAddResult(emptyList()) }
        running.cancelAndJoin()

        assertTrue(leftOut.localFilePath in LocalLibraryRefreshStore(storeFile).read().knownFiles(null))
    }

    @Test
    fun `libraries imported before this feature are adopted by the next scan`() = runTest {
        val song = put("a")
        refresher.recordScan(null, listOf(song))
        assertFalse(storeFile.exists())

        repository.addScannedSongsToLocalFilesPlaylistWithResult(listOf(song))
        refresher.recordScan(null, listOf(song))
        put("b")
        assertEquals(1, refresher.refresh().added)

        refresher.recordScan(Uri.parse("content://tree/browsed-only"), listOf(song))
        assertEquals(listOf(null), LocalLibraryRefreshStore(storeFile).read().sources.map { it.treeUri })
    }

    /** 测试环境的主存储不在 /storage/emulated/0 */
    private val musicDirectory =
        requireNotNull(localTreeDirectory("content://com.android.externalstorage.documents/tree/primary%3AMusic"))

    @Test
    fun `a removed folder is no longer scanned until the removal is undone`() = runTest {
        val tree = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        storage.readableTrees += tree
        val song = put("a", treeUri = tree)
        scanAndImport(song, treeUri = tree)

        val removal = LocalLibraryRemover(repository).remove(listOf(song)) {
            refresher.forgetFolder(musicDirectory)
        }
        assertEquals(1, removal.removedCount)
        put("b", treeUri = tree)
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        assertTrue(scans.isEmpty())
        assertTrue(localFiles().isEmpty())

        assertTrue(removal.undo())
        assertEquals(1, refresher.refresh().added)
        assertEquals(setOf("a", "b"), localFiles().toSet())
    }

    @Test
    fun `removing a folder keeps the device scan and other folders`() = runTest {
        val music = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        val nested = "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FAlbum"
        val sibling = "content://com.android.externalstorage.documents/tree/primary%3AMusic2"
        storage.readableTrees += listOf(music, nested, sibling)
        val song = put("a", treeUri = music)
        put("a")
        scanAndImport(treeUri = null)
        scanAndImport(song, treeUri = music)
        scanAndImport(treeUri = nested)
        scanAndImport(treeUri = sibling)

        LocalLibraryRemover(repository).remove(listOf(song)) {
            refresher.forgetFolder(musicDirectory)
        }

        assertEquals(listOf(null, sibling), LocalLibraryRefreshStore(storeFile).read().sources.map { it.treeUri })
        // 全盘扫描还看得到这首歌，不能又把它加回来
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        assertTrue(localFiles().isEmpty())
    }

    @Test
    fun `new files in a removed folder stay out until the folder is added again`() = runTest {
        val tree = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        diskDirectory = musicDirectory
        val song = put("a")
        scanAndImport(song)
        val undo = refresher.forgetFolder(musicDirectory)
        repository.removeSongsFromPlaylistByIdentity(LocalFilesPlaylist.SYSTEM_ID, listOf(song))

        // 全盘扫描还在继续，但移除过的文件夹不能因为多了一个文件又冒出来
        put("new recording")
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        assertTrue(localFiles().isEmpty())

        storage.readableTrees += tree
        scanAndImport(put("a", treeUri = tree), treeUri = tree)
        put("b")
        put("b", treeUri = tree)
        assertEquals(1, refresher.refresh().added)
        assertEquals(setOf("a", "b"), localFiles().toSet())
        assertTrue(LocalLibraryRefreshStore(storeFile).read().removedFolders.isEmpty())

        undo()
        put("c")
        assertEquals(1, refresher.refresh().added)
    }

    @Test
    fun `undoing a folder removal lets the device scan add its new files`() = runTest {
        diskDirectory = musicDirectory
        scanAndImport(put("a"))

        refresher.forgetFolder(musicDirectory)()

        put("b")
        assertEquals(1, refresher.refresh().added)
    }

    @Test
    fun `a subfolder added after its parent was removed is scanned on its own`() = runTest {
        val subfolder = "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FKept"
        storage.readableTrees += subfolder
        diskDirectory = musicDirectory
        scanAndImport(put("outside"))
        refresher.forgetFolder(musicDirectory)
        scanAndImport(put("Kept/a", treeUri = subfolder), treeUri = subfolder)

        put("outside too")
        put("Kept/b", treeUri = subfolder)
        refresher.refresh()

        assertEquals(setOf("outside", "a", "b"), localFiles().toSet())
        assertEquals(setOf(musicDirectory), LocalLibraryRefreshStore(storeFile).read().removedFolders)
    }

    @Test
    fun `files the device scan sees first still join a subfolder that was added back`() = runTest {
        val subfolder = "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FKept"
        storage.readableTrees += subfolder
        diskDirectory = musicDirectory
        scanAndImport(put("outside"))
        refresher.forgetFolder(musicDirectory)
        scanAndImport(put("Kept/a", treeUri = subfolder), treeUri = subfolder)

        put("outside too")
        put("Kept/b")
        put("Kept/b", treeUri = subfolder)
        refresher.refresh()

        assertEquals(setOf("outside", "a", "b"), localFiles().toSet())
    }

    @Test
    fun `a scan that was running when its folder was removed does not bring the folder back`() = runTest {
        val tree = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        storage.readableTrees += tree
        diskDirectory = musicDirectory
        scanAndImport(put("a", treeUri = tree), treeUri = tree)
        put("b", treeUri = tree)
        duringScan = { refresher.forgetFolder(musicDirectory) }

        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())

        assertTrue(LocalLibraryRefreshStore(storeFile).read().sources.isEmpty())
        duringScan = {}
        put("c", treeUri = tree)
        assertEquals(LocalLibraryRefreshResult(), refresher.refresh())
        assertEquals(listOf("a"), localFiles())
    }

    @Test
    fun `songs that are also in a playlist stay there after leaving the library`() = runTest {
        val both = put("both")
        val playlistOnly = put("playlist only")
        scanAndImport(both)
        val playlist = repository.createPlaylistWithScannedSongs("Mix", listOf(both, playlistOnly))

        val removal = LocalLibraryRemover(repository).remove(listOf(both, playlistOnly))

        assertEquals(1, removal.removedCount)
        assertEquals(2, removal.stillListedCount)
        assertTrue(localFiles().isEmpty())
        assertEquals(2, songsOf(playlist.id).size)

        var stopped = false
        val nothing = LocalLibraryRemover(repository).remove(listOf(playlistOnly)) { stopped = true; suspend {} }
        assertEquals(0, nothing.removedCount)
        assertFalse(stopped)
    }

    @Test
    fun `confirming a removal after reindexing only affects the selected file and can be undone`() = runTest {
        val selected = put("selected").copy(mediaUri = mediaStoreUri(1))
        val other = put("other").copy(mediaUri = mediaStoreUri(1))
        scanAndImport(selected.copy(mediaUri = mediaStoreUri(2)), other)
        val before = localFiles()
        val removal = LocalLibraryRemover(repository).remove(listOf(selected))
        assertEquals(1, removal.removedCount)
        assertEquals(listOf("other"), localFiles())
        assertTrue(removal.undo())
        assertEquals(before, localFiles())
        LocalLibraryRemover(repository).removeDeletedFiles(listOf(selected))
        assertEquals(listOf("other"), localFiles())
    }

    @Test
    fun `deleting a downloaded file drops the library entry that points at it`() = runTest {
        val deleted = put("deleted")
        scanAndImport(deleted, put("kept"))

        // 两边记录同一个文件的写法可能不一样
        LocalLibraryRemover(repository).removeDeletedFiles(
            listOf(
                fileSong(path = null, mediaUri = "file://${deleted.localFilePath}")
            )
        )

        assertEquals(listOf("kept"), localFiles())
    }
}
