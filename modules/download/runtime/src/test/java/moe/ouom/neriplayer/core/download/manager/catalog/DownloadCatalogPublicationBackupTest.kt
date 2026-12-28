package moe.ouom.neriplayer.core.download.manager.catalog

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.CatalogPublishMode
import moe.ouom.neriplayer.core.download.FastIndexPersistenceRequest
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogBackupPace
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogDelta
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogStore
import moe.ouom.neriplayer.core.download.catalog.MANAGED_LIBRARY_CATALOG_BACKUP_SUFFIX
import moe.ouom.neriplayer.core.download.catalog.pendingCatalogBackupFile
import moe.ouom.neriplayer.core.download.catalog.readManagedCatalogBackupFile
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomFixture
import moe.ouom.neriplayer.core.download.manager.state.DownloadCatalogPersistenceState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongDeleteState
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DownloadCatalogPublicationBackupTest {
    private val fixture = DownloadExecutionRoomFixture()
    private val context: Context = fixture.context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clockMs = AtomicLong(1_000L)
    private val store = catalogStore(
        DownloadedSongCatalogBackupPace(minIntervalMs = INTERVAL_MS, nowMs = clockMs::get)
    )
    private val persistence = DownloadCatalogPersistenceState<FastIndexPersistenceRequest>()
    private val catalog = DownloadedSongCatalogState()
    private val publication = DownloadCatalogPublication(
        scope = scope,
        downloadedSongCatalog = catalog,
        downloadedSongDeletes = DownloadedSongDeleteState(),
        catalogPersistence = persistence,
        downloadedSongCatalogStore = store,
        port = object : DownloadCatalogPublicationPort {
            override suspend fun awaitAllDownloadedSongDeletions(): Boolean = true

            override fun persistDownloadedSongsCatalog(
                context: Context,
                songs: List<DownloadedSong>
            ): Boolean = store.persist(context, songs)

            override fun scanLocalFiles(context: Context, forceRefresh: Boolean) = Unit
        }
    )
    private val runtime = catalogRuntime(scope, catalog, publication)
    private val backupFile = File(context.filesDir, CACHE_FILE_NAME + MANAGED_LIBRARY_CATALOG_BACKUP_SUFFIX)
    private var previousDatabase: NeriUserDataDatabase? = null

    @Before
    fun setUp() {
        previousDatabase = NeriUserDataDatabase.replaceForTest(fixture.database)
    }

    @After
    fun tearDown() {
        scope.cancel()
        NeriUserDataDatabase.replaceForTest(previousDatabase)
        fixture.close()
    }

    @Test
    fun `concurrent completions keep both songs visible and playable by path`() {
        val first = song(1L)
        val second = song(2L)
        catalog.publishWhileContended(
            competingWrite = { runtime.publishOptimisticDownloadedSongs(context, listOf(first)) },
            currentWrite = { runtime.publishOptimisticDownloadedSongs(context, listOf(second)) }
        )

        assertEquals(listOf(second, first), catalog.songs.value)
        assertEquals(first, catalog.index.songsByLocalReference[first.filePath])
        assertEquals(second, catalog.index.songsByLocalReference[second.filePath])
    }

    @Test
    fun `one completed song appears immediately and queues only its own update without a scan`() {
        val library = (256L downTo 1L).map(::song)
        publication.publishDownloadedSongs(context, library, persistCatalog = false)
        val added = song(257L)

        synchronized(persistence.lock) {
            runtime.publishOptimisticDownloadedSongs(context, listOf(added))

            assertEquals(listOf(added) + library, catalog.songs.value)
            val pending = persistence.drainPendingDelta()
            assertFalse(pending.full)
            assertEquals(DownloadedSongCatalogDelta(listOf(added), emptySet()), pending.delta)
            assertNull(persistence.reconcileJob)
        }
    }

    @Test
    fun `a scan cannot overwrite a download published while it waits to commit`() {
        val added = song(2L)
        val revision = catalog.persistenceRevision()
        val metadata = catalog.metadataRevision()
        val accepted = catalog.publishWhileContended(
            competingWrite = {
                publication.publishScannedDownloadedSongsIfCurrent(
                    context, listOf(song(1L)), "old", revision, metadata
                )
            },
            currentWrite = { publication.publishDownloadedSongs(context, listOf(added), persistCatalog = false) }
        )

        assertFalse(accepted)
        assertEquals(listOf(added), catalog.songs.value)
        assertEquals(added, catalog.index.songsByLocalReference[added.filePath])
        assertNull(catalog.rootKey)
    }

    @Test
    fun `a scan cannot replace song details edited since it started`() {
        val edited = song(1L).copy(name = "Edited title")
        publication.publishDownloadedSongs(context, listOf(edited), persistCatalog = false)
        val revision = catalog.persistenceRevision()
        val metadata = catalog.metadataRevision()
        catalog.advanceMetadataRevision()

        val accepted = publication.publishScannedDownloadedSongsIfCurrent(
            context, listOf(song(1L)), "old", revision, metadata
        )

        assertFalse(accepted)
        assertEquals(listOf(edited), catalog.songs.value)
        assertEquals(edited, catalog.index.songsByLocalReference[edited.filePath])
        assertNull(persistence.persistJob)
    }

    @Test
    fun `consecutive downloads share one full backup that is still written when they stop`() = runBlocking {
        publish(song(1L))
        awaitCondition { backupIds() == listOf(1L) }

        publish(song(2L), song(1L))
        awaitCondition { pendingCatalogBackupFile(backupFile).isFile }
        assertEquals(listOf(1L), backupIds())

        // 此刻进程退出，新进程仍要拿到第二首的完整信息
        val restored = withContext(Dispatchers.IO) { catalogStore().restore(context) }.orEmpty()
        assertEquals(listOf(2L, 1L), restored.map(DownloadedSong::id))
        assertEquals("lyric 2", restored.first().originalLyric)

        clockMs.addAndGet(INTERVAL_MS)
        awaitCondition { backupIds() == listOf(2L, 1L) && !pendingCatalogBackupFile(backupFile).exists() }
        assertNull(store.pendingBackupDelayMs())
    }

    @Test
    fun `a deleted song stays deleted when neither the backup nor the database can be used`() = runBlocking {
        publish(song(1L))
        awaitCondition { backupIds() == listOf(1L) }
        publish(song(2L), song(1L))
        awaitCondition { pendingCatalogBackupFile(backupFile).isFile }

        withContext(Dispatchers.IO) {
            val deletion = DownloadedSongCatalogDelta(upserts = emptyList(), removedStableKeys = setOf("2|netease|"))
            store.persistDelta(context, deletion, snapshot = failingFirstRead(song(1L)))
        }
        fixture.database.close()

        val restored = withContext(Dispatchers.IO) { catalogStore().restore(context) }.orEmpty()
        assertEquals(listOf(1L), restored.map(DownloadedSong::id))
    }

    @Test
    fun `songs still waiting to be saved are not saved for a folder chosen meanwhile`() = runBlocking {
        publish(song(1L))
        try {
            ManagedDownloadStorage.updateConfiguredTreeUri(OTHER_FOLDER)

            persistence.persistJob?.join()

            assertNull(backupIds())
            val folderKey = ManagedDownloadStorage.currentSnapshotCacheKey(context)
            assertEquals(0, fixture.database.managedLibraryItemDao().findAll(folderKey).size)
        } finally {
            ManagedDownloadStorage.updateConfiguredTreeUri(null)
        }
    }

    /** 整份备份写到一半失败，之后恢复正常 */
    private fun failingFirstRead(song: DownloadedSong) = object : AbstractList<DownloadedSong>() {
        private var failed = false
        override val size = 1

        override fun get(index: Int): DownloadedSong {
            if (!failed) {
                failed = true
                error("simulated full disk")
            }
            return song
        }
    }

    private fun publish(vararg songs: DownloadedSong) {
        publication.publishDownloadedSongs(
            context = context,
            songs = songs.toList(),
            persistCatalog = true,
            catalogPublishMode = CatalogPublishMode.DELTA
        )
    }

    private fun backupIds(): List<Long>? {
        return readManagedCatalogBackupFile(backupFile, ManagedDownloadStorage.currentSnapshotCacheKey(context))
            ?.map(DownloadedSong::id)
    }

    private suspend fun awaitCondition(condition: () -> Boolean) = withTimeout(10_000L) {
        while (!condition()) delay(20L)
    }

    private fun catalogStore(
        pace: DownloadedSongCatalogBackupPace = DownloadedSongCatalogBackupPace()
    ) = DownloadedSongCatalogStore(
        cacheFileName = CACHE_FILE_NAME,
        snapshotCacheKeyProvider = ManagedDownloadStorage::currentSnapshotCacheKey,
        loggerTag = "DownloadCatalogPublicationBackupTest",
        backupPace = pace
    )

    private fun song(id: Long) = DownloadedSong(
        id = id,
        name = "Song $id",
        artist = "Artist",
        album = "Album",
        filePath = "/music/$id.flac",
        fileSize = 100L,
        downloadTime = id,
        originalLyric = "lyric $id",
        stableKey = "$id|netease|"
    )

    private companion object {
        const val CACHE_FILE_NAME = "catalog-backup-pace-test.json"
        const val INTERVAL_MS = 200L
        const val OTHER_FOLDER = "content://com.android.externalstorage.documents/tree/0000-0000%3AMusic"
    }
}
