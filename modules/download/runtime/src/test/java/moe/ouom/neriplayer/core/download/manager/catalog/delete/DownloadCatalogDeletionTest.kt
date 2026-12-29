package moe.ouom.neriplayer.core.download.manager.catalog.delete

import android.content.Context
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.DownloadedSongDeleteSession
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.catalog.PersistentDownloadedSongDeleteIntentStore
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexMutationResult
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearFence
import moe.ouom.neriplayer.core.download.manager.batch.DownloadTaskCancellation
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.DownloadCatalogScan
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.FolderScanTestHarness
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.state.DownloadCatalogPersistenceState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongDeleteState
import moe.ouom.neriplayer.core.download.storage.operation.content.toStoredEntry
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeletePhase
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeleteResult
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DownloadCatalogDeletionTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val folders = FolderScanTestHarness(directory)
    private val context get() = folders.context
    private val manager = GlobalDownloadManager
    private val deletes = DownloadedSongDeleteState()
    private var physicalRequests = 0
    private val port = object : DownloadCatalogDeletionPort by mock(DownloadCatalogDeletionPort::class.java) {
        override fun requestAllDownloadTaskCancellation(purpose: DownloadClearPurpose, forceConvergence: Boolean) =
            Job().apply { complete() }

        override suspend fun deleteDownloadedSongsOnIo(
            appContext: Context,
            session: DownloadedSongDeleteSession
        ): DownloadedSongDeleteResult {
            physicalRequests++
            return DownloadedSongDeleteResult(session.targetSongs, emptyList())
        }
    }
    private val deletion by lazy {
        DownloadCatalogDeletion(manager.scope, folders.publication, manager.clearRecovery,
            manager.downloadAdmissionGate, folders.catalog, deletes, mock(DownloadScheduling::class.java), port)
    }

    @Before
    fun setUp() {
        folders.setUp()
        check(!PersistentDownloadedSongDeleteIntentStore.hasPending(context))
    }

    @After
    fun tearDown() {
        PersistentDownloadedSongDeleteIntentStore.clear(context)
        folders.tearDown()
    }

    @Test
    fun `migration defers physical deletion and restores the hidden song`() = runBlocking {
        val target = listOf(song(101L))
        folders.catalog.publishSongs(target)

        val result = ManagedDownloadDirectoryMutationFence.closeAndDrain().use {
            deletion.deleteDownloadedSongsWithResultImpl(context, target)
        }

        assertEquals(0, physicalRequests)
        assertEquals(DownloadedSongDeletePhase.WAITING_FOR_DIRECTORY, deletes.progress.value?.phase)
        assertEquals(target, result.failedSongs)
        assertTrue(result.deletedSongs.isEmpty())
        assertTrue(File(target.single().filePath).isFile)
        assertEquals(target, folders.catalog.songs.value)
    }

    @Test
    fun `only confirmed deletions disappear from the saved index`() = runBlocking {
        val removed = song(101L)
        // 目录外的引用没有删除权限
        val outside = song(102L, directory.newFolder("outside"))
        val untouched = song(103L)
        val result = deleteFiles(listOf(removed, outside))

        assertEquals(listOf(removed), result.deletedSongs)
        assertEquals(listOf(outside), result.failedSongs)
        assertFalse(File(removed.filePath).exists())
        assertTrue(File(outside.filePath).isFile)
        val entries = requireNotNull(ManagedDownloadStorage.fastIndexForTest()
            .readFastIndexWithRootEntriesBlocking(context)).entries
        assertEquals(setOf(outside.stableKey, untouched.stableKey), entries.map { it.stableKey }.toSet())
    }

    @Test
    fun `full deletion keeps a refused audio file in failed songs and leaves the delete intent pending`() = runBlocking {
        folders.useCard()
        val card = folders.card
        val targets = listOf("Keep", "Remove").mapIndexed { index, name ->
            folders.storeSong(card.file(""), name)
            val audio = card.file("$name.mp3")
            DownloadedSong(101L + index, name, "Artist", "Album", card.document(audio.name).toString(),
                audio.length(), audio.lastModified(), stableKey = "$name|netease|")
        }
        val (refused, removed) = targets
        card.deleteDenied = card.file("Keep.mp3")

        val result = try {
            deleteFiles(targets, full = true)
        } finally {
            card.deleteDenied = null
        }

        assertEquals(listOf(refused), result.failedSongs)
        assertEquals(listOf(removed), result.deletedSongs)
        assertTrue(card.file("Keep.mp3").isFile)
        assertFalse(card.file("Remove.mp3").exists())
        assertTrue(PersistentDownloadedSongDeleteIntentStore.hasPending(context))
        val intent = requireNotNull(PersistentDownloadedSongDeleteIntentStore.read(context))
        assertTrue(refused.filePath in intent.ownedReferences)
    }

    @Test
    fun `full deletion clears uncatalogued artifacts before saving the empty catalog`() = runBlocking {
        val targets = listOf(song(101L), song(102L))
        val root = folders.rootKey()
        folders.recordArtifact(root, "absent-from-catalog")
        targets.forEach { folders.recordArtifact(root, requireNotNull(it.stableKey)) }
        val index = ManagedDownloadStorage.fastIndexForTest()
        assertEquals(2, requireNotNull(index.readFastIndexWithRootEntriesBlocking(context)).entries.size)
        val atSave = mutableListOf<Set<String>>()
        val scan = mock(DownloadCatalogScan::class.java) {
            atSave.add(runBlocking { folders.recordedArtifacts(root) })
            true
        }

        val result = deleteFiles(targets, full = true, scan = scan)

        assertTrue(result.failedSongs.isEmpty())
        assertFalse(result.physicalCleanupPending)
        assertEquals(listOf(emptySet<String>()), atSave)
        assertTrue(folders.recordedArtifacts(root).isEmpty())
        assertTrue(requireNotNull(index.readFastIndexWithRootEntriesBlocking(context)).entries.isEmpty())
    }

    private suspend fun song(id: Long, folder: File = folders.defaultFolder): DownloadedSong {
        val song = testSong(id).copy(channelId = "netease", audioId = id.toString())
        val audio = File(folder, "$id.mp3").apply { writeBytes(ByteArray(64)) }.toStoredEntry()
        val saved = ManagedDownloadStorage.upsertCompleteFastIndexEntry(context, song, audio, "FINALIZED", null)
        assertTrue(saved is ManagedLibraryFastIndexMutationResult.Updated)
        return DownloadedSong(id, song.name, song.artist, song.album, audio.reference, audio.sizeBytes,
            audio.lastModifiedMs, stableKey = song.stableKey())
    }

    private suspend fun deleteFiles(
        targets: List<DownloadedSong>,
        full: Boolean = false,
        scan: DownloadCatalogScan = manager.catalogScan
    ): DownloadedSongDeleteResult {
        val session = deletion.beginDownloadedSongDeleteSession(context, targets, full)
        return try {
            DownloadCatalogDeleteFiles(
                AudioDownloadManager.operationRegistry, deletion, DownloadCatalogPersistenceState(), folders.publication,
                scan, manager.clearCoordinator, mock(DownloadClearFence::class.java), manager.clearRecovery,
                folders.catalog, manager.managedDownloadArtifactCoordinator, manager.taskStore,
                mock(DownloadTaskCancellation::class.java)
            ).deleteDownloadedSongsOnIo(context, session)
        } finally {
            deletion.endDownloadedSongDeletion(session.deletionKeys)
        }
    }
}
