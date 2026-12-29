package moe.ouom.neriplayer.core.download.storage.queue

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteException
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.PendingDownloadQueueEntry
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomFixture
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.storage.CANCELLED_DOWNLOAD_KEYS_FILE_NAME
import moe.ouom.neriplayer.core.download.storage.ManagedDownloadStorageJsonCodec
import moe.ouom.neriplayer.core.download.storage.PENDING_DOWNLOAD_QUEUE_FILE_NAME
import moe.ouom.neriplayer.data.identity.stableKey
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DownloadRecoveryRoomStoreTest {
    @get:Rule
    val files = TemporaryFolder()
    private val fixture = DownloadExecutionRoomFixture()
    private val context = object : ContextWrapper(fixture.context) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = files.root
    }
    private val store = DownloadRecoveryRoomStore(context, fixture.database)
    private val song = testSong(1L)
    private val queueKey = DownloadRecoveryRoomStore.PENDING_QUEUE_CUTOVER_STATE_KEY
    private val cancelledKey = DownloadRecoveryRoomStore.CANCELLED_KEYS_CUTOVER_STATE_KEY

    @After
    fun tearDown() = fixture.close()

    @Test
    fun `ordinary queue edits and reads leave legacy downloads and cancellations for bootstrap`() = runTest {
        writeLegacyFiles()
        val queue = File(files.root, PENDING_DOWNLOAD_QUEUE_FILE_NAME)
        val cancellations = File(files.root, CANCELLED_DOWNLOAD_KEYS_FILE_NAME)
        val queueBytes = queue.readBytes()
        val cancelledBytes = cancellations.readBytes()
        val other = testSong(2L)
        val (kept, removed) = store.upsertPendingDownloadQueue(listOf(song, other))
        assertNull(metadata(queueKey))
        assertEquals(listOf(kept, removed), store.listPendingQueuedDownloads().map { it.operationId })
        assertNull(metadata(queueKey))

        store.removePendingDownloadQueueEntries(listOf(other.stableKey()))

        assertNull(fixture.state(removed))
        assertEquals("QUEUED", fixture.state(kept))
        assertEquals(listOf(kept), store.listPendingQueuedDownloads().map { it.operationId })
        assertNull(metadata(queueKey))
        assertNull(metadata(cancelledKey))
        assertArrayEquals(queueBytes, queue.readBytes())
        assertArrayEquals(cancelledBytes, cancellations.readBytes())

        store.bootstrapLegacyFilesOnce()

        assertEquals("QUEUED", fixture.state("legacy"))
        assertEquals(testSong(3L).stableKey(), fixture.row("legacy").stableKey)
        assertEquals("CANCEL_REQUESTED", fixture.state(kept))
    }

    @Test
    fun `a failed clear leaves the queue and both migration markers unchanged`() = runTest {
        val id = store.upsertPendingDownloadQueue(listOf(song)).single()
        val db = fixture.database.openHelper.writableDatabase
        // 在第二个标记落盘时中断，检查整次清空是否一起回滚
        db.execSQL("""
            CREATE TRIGGER reject_clear BEFORE INSERT ON migration_metadata
            WHEN NEW.key = '$cancelledKey'
            BEGIN SELECT RAISE(ABORT, 'clear interrupted'); END
        """.trimIndent())

        val failure = runCatching { store.clearPendingDownloadQueue() }.exceptionOrNull()
        assertTrue(failure.toString(), failure is SQLiteException)
        assertEquals("QUEUED", fixture.state(id))
        assertNull(metadata(queueKey))
        assertNull(metadata(cancelledKey))
    }

    @Test
    fun `bootstrap after a clear neither restores old downloads nor cancels a new request`() = runTest {
        writeLegacyFiles()
        val old = store.upsertPendingDownloadQueue(listOf(song)).single()
        store.clearPendingDownloadQueue()
        assertNull(fixture.state(old))
        val fresh = store.upsertPendingDownloadQueue(listOf(song), userInitiated = true).single()

        store.bootstrapLegacyFilesOnce()

        assertEquals(listOf(fresh), store.listPendingQueuedDownloads().map { it.operationId })
        assertEquals("QUEUED", fixture.state(fresh))
        assertEquals(DownloadRecoveryRoomStore.USER_CLEARED_STATE, metadata(queueKey))
        assertEquals(DownloadRecoveryRoomStore.USER_CLEARED_STATE, metadata(cancelledKey))
    }

    @Test
    fun `a forced download stages a new request while its predecessor is running`() = runTest {
        val previous = request(song)
        fixture.upsert(previous, "RUNNING")

        val id = store.upsertWaitingStorageMutation(
            listOf(song), userInitiated = true, forceNewOperationForStableKeys = setOf(song.stableKey())
        ).single()

        assertNotEquals(previous.operationId, id)
        assertEquals("RUNNING", fixture.state(previous.operationId))
        assertEquals(WAITING_STORAGE_MUTATION_OPERATION_STATE, fixture.state(id))
        val replacement = checkNotNull(fixture.read(id))
        assertEquals(song.stableKey(), replacement.song.stableKey())
        assertNotEquals(previous.artifactLeaseId, replacement.artifactLeaseId)
    }

    @Test
    fun `a new user request never reuses a removed waiting identity in the same clear epoch`() = runTest {
        val first = store.upsertWaitingStorageMutation(listOf(song), userInitiated = true).single()
        val fixed = DownloadRecoveryRoomStore.waitingStorageMutationOperationId(
            fixture.row(first).libraryId, song.stableKey(), PersistentDownloadClearFenceStore.currentEpoch(context)
        )
        assertEquals(first, store.upsertWaitingStorageMutation(listOf(song), userInitiated = true).single())
        fixture.operationDao.delete(first)
        val second = store.upsertWaitingStorageMutation(listOf(song), userInitiated = true).single()

        assertNotEquals(fixed, first)
        assertNotEquals(fixed, second)
        assertNotEquals(first, second)
        assertEquals(second, fixture.read(second)?.operationId)
        assertEquals(listOf(second), store.listWaitingStorageMutations().map { it.request.operationId })
    }

    private suspend fun metadata(key: String) =
        fixture.database.syncMetadataDao().getMigrationMetadata(key)?.value

    private fun writeLegacyFiles() {
        val legacy = testSong(3L)
        val entry = PendingDownloadQueueEntry(legacy.stableKey(), legacy, 0, 10L, operationId = "legacy")
        files.newFile(PENDING_DOWNLOAD_QUEUE_FILE_NAME).writeText(
            ManagedDownloadStorageJsonCodec.serializePendingDownloadQueuePayload(listOf(entry), 10L)
        )
        files.newFile(CANCELLED_DOWNLOAD_KEYS_FILE_NAME).writeText(
            ManagedDownloadStorageJsonCodec.serializeCancelledDownloadKeysPayload(setOf(song.stableKey()), 20L)
        )
    }
}
