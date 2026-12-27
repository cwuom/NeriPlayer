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
    private val publication = DownloadCatalogPublication(
        scope = scope,
        downloadedSongCatalog = DownloadedSongCatalogState(),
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
