package moe.ouom.neriplayer.core.startup

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.room.Room
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.integration.legacy.DownloadLegacyStorageAccess
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.core.startup.legacy.LegacyDownloadUpgradeCoordinator
import moe.ouom.neriplayer.core.startup.legacy.LegacyDownloadUpgradeResult
import moe.ouom.neriplayer.core.startup.legacy.LegacyUpgradeLaunchCounter
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.MigrationMetadataEntity
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingPhase
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 横幅跟着升级状态走，没有旧数据的启动不能碰它 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class LegacyDownloadUpgradeStateTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val state get() = ManagedLibraryProcessingCoordinator.state.value
    private lateinit var database: NeriUserDataDatabase
    private lateinit var coordinator: LegacyDownloadUpgradeCoordinator

    @Before
    fun setUp() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        coordinator = LegacyDownloadUpgradeCoordinator(context, database)
        clearState()
    }

    @After
    fun tearDown() = runBlocking {
        clearState()
        database.close()
    }

    @Test
    fun `an upgraded user sees no upgrade while the start waits for a busy database`() = runBlocking {
        assertTrue(upgradeWithoutBannerOnBusyDatabase().isSettled)
    }

    @Test
    fun `rows left behind by a cleared queue do not count as an upgrade`() = runBlocking {
        insertLegacyRow("7|netease|")
        assertTrue(coordinator.hasRowsToUpgrade())

        markCleared(DownloadLegacyStorageAccess.PENDING_QUEUE_CUTOVER_STATE_KEY)
        assertTrue(coordinator.hasRowsToUpgrade())
        markCleared("legacy_download_upgrade_queue_suppressed:7|netease|")

        assertFalse(coordinator.hasRowsToUpgrade())
        assertTrue(upgradeWithoutBannerOnBusyDatabase().isUserClearSuppressed)
    }

    @Test
    fun `real legacy rows still upgrade and ask for a new index`() = runBlocking {
        insertLegacyRow("7|netease|")

        val result = LegacyJsonCleanupScheduler.runDownloadUpgradeOnce(context, coordinator)

        assertEquals(1, result.rowsCompleted)
        assertTrue(result.isSettled)
        assertEquals(ManagedLibraryProcessingReason.LEGACY_DATABASE_UPGRADE, state.reason)
        assertEquals(ManagedLibraryProcessingPhase.REBUILDING_INDEX, state.phase)
        assertEquals(1, state.processed)
    }

    @Test
    fun `an old waiting download is queued again`() = runBlocking {
        insertLegacyRow("7|netease|", waitingDownload("7|netease|"))

        assertEquals(1, coordinator.execute().rowsCompleted)

        val operation = database.downloadOperationDao().findAll().single()
        assertEquals("7|netease|" to "QUEUED", operation.stableKey to operation.state)
    }

    @Test
    fun `an old waiting download stays away after the user cleared the queue`() = runBlocking {
        insertLegacyRow("7|netease|", waitingDownload("7|netease|"))
        markCleared(DownloadLegacyStorageAccess.PENDING_QUEUE_CUTOVER_STATE_KEY)

        val result = coordinator.execute()

        assertTrue(database.downloadOperationDao().findAll().isEmpty())
        // 旧行只是搁置，不能当成已导入删掉
        assertEquals(0, result.rowsCompleted)
        assertEquals(1, result.rowsSuppressedByUserClear)
        assertTrue(result.isUserClearSuppressed)
        assertFalse(coordinator.hasRowsToUpgrade())
    }

    @Test
    fun `an upgrade that was cut off after its rows still finishes the index`() = runBlocking {
        val operationId = checkNotNull(
            ManagedLibraryProcessingCoordinator.tryBeginExclusive(
                context,
                ManagedLibraryProcessingReason.LEGACY_DATABASE_UPGRADE,
                ManagedLibraryProcessingPhase.UPGRADING_DATABASE
            )
        )
        ManagedLibraryProcessingCoordinator.updateProgress(context, operationId, processed = 3, total = 3)
        ManagedLibraryProcessingCoordinator.waitingForRetry(context, operationId)

        LegacyJsonCleanupScheduler.runDownloadUpgradeOnce(context, coordinator)

        assertEquals(operationId, state.operationId)
        assertEquals(ManagedLibraryProcessingPhase.REBUILDING_INDEX, state.phase)
    }

    @Test
    fun `a quarantined song is retried on the next start and not after every scan`() = runBlocking {
        insertLegacyRow("legacy:song", """{"stableKey":"legacy:song","audioFileName":"song.mp3"}""")
        assertEquals(1, coordinator.execute().rowsQuarantined)

        listOf("launch-1", "launch-2").forEach { launch ->
            val thisStart = LegacyDownloadUpgradeCoordinator(context, database, LegacyUpgradeLaunchCounter(launch))
            assertEquals(1, thisStart.requeueResolvableQuarantinedRows(scannedSong()))
            // 真正的下载目录里没有这个文件，升级时又会隔离
            assertEquals(1, LegacyJsonCleanupScheduler.runDownloadUpgradeOnce(context, thisStart).rowsQuarantined)
            assertEquals("the next scan of this start", 0, thisStart.requeueResolvableQuarantinedRows(scannedSong()))
        }

        val laterStart = LegacyDownloadUpgradeCoordinator(context, database, LegacyUpgradeLaunchCounter("launch-3"))
        assertEquals(0, laterStart.requeueResolvableQuarantinedRows(scannedSong()))
        assertFalse(laterStart.hasRowsToUpgrade())
    }

    @Test
    fun `two quarantined rows of one song stay ambiguous after one of them used up its retries`() = runBlocking {
        insertLegacyRow("legacy:a", """{"stableKey":"legacy:a","audioFileName":"song.mp3"}""")
        insertLegacyRow(
            "legacy:b",
            """{"stableKey":"legacy:b","audioFileName":"song.mp3","legacyQuarantineRequeueLaunches":"2|earlier"}"""
        )
        assertEquals(2, coordinator.execute().rowsQuarantined)

        assertEquals(0, coordinator.requeueResolvableQuarantinedRows(scannedSong()))
    }

    /** 数据库被占住时检查横幅，这段时间越长用户越容易看到它，退出也会把状态留给下次启动 */
    private suspend fun upgradeWithoutBannerOnBusyDatabase(): LegacyDownloadUpgradeResult = coroutineScope {
        val writing = CountDownLatch(1)
        val finishWriting = CountDownLatch(1)
        val writer = thread(name = "large-library-write") {
            database.runInTransaction {
                writing.countDown()
                finishWriting.await(30, TimeUnit.SECONDS)
            }
        }
        assertTrue(writing.await(10, TimeUnit.SECONDS))

        val stateWrites = StateWrites(context)
        val upgrade = async(Dispatchers.IO) {
            LegacyJsonCleanupScheduler.runDownloadUpgradeOnce(stateWrites, coordinator)
        }
        try {
            delay(BUSY_DATABASE_MS)
            assertFalse("the start must still be waiting for the database", upgrade.isCompleted)
            assertEquals(ManagedLibraryProcessingState.Idle, state)
            assertTrue("a kill now must leave nothing to resume", processingPreferences().all.isEmpty())
        } finally {
            finishWriting.countDown()
        }

        val result = upgrade.await()
        writer.join(TimeUnit.SECONDS.toMillis(10))
        assertEquals(ManagedLibraryProcessingState.Idle, state)
        assertEquals(0, stateWrites.count.get())
        result
    }

    private fun scannedSong(): DownloadLibrarySnapshot {
        val audio = StoredEntry(
            name = "song.mp3",
            reference = "content://current/song.mp3",
            mediaUri = "content://current/song.mp3",
            localFilePath = null,
            sizeBytes = 64L,
            lastModifiedMs = 1L
        )
        val metadata = DownloadedAudioMetadata(stableKey = "42|netease|", audioFileName = audio.name)
        return DownloadLibrarySnapshot(
            audioEntries = listOf(audio),
            audioEntriesByLookupKey = emptyMap(),
            metadataEntriesByAudioName = emptyMap(),
            metadataByAudioName = mapOf(audio.name to metadata),
            audioEntriesWithoutMetadata = emptyList(),
            audioEntriesByStableKey = mapOf("42|netease|" to listOf(audio)),
            audioEntriesBySongId = emptyMap(),
            audioEntriesByMediaUri = emptyMap(),
            audioEntriesByRemoteTrackKey = emptyMap(),
            coverEntriesByName = emptyMap(),
            lyricEntriesByName = emptyMap(),
            knownReferences = setOf(audio.reference)
        )
    }

    private fun insertLegacyRow(
        stableKey: String,
        payload: String = """{"stableKey":"$stableKey","download_cancelled_key":{"stable_key":"$stableKey"}}"""
    ) {
        val table = LegacyDownloadUpgradeCoordinator.PAYLOAD_TABLE
        database.openHelper.writableDatabase.apply {
            execSQL("CREATE TABLE IF NOT EXISTS $table (stable_key TEXT NOT NULL PRIMARY KEY, payload_json TEXT NOT NULL)")
            execSQL(
                "INSERT INTO $table (stable_key, payload_json) VALUES (?, ?)",
                arrayOf(stableKey, payload)
            )
        }
    }

    private fun waitingDownload(stableKey: String) = """
        {"stableKey":"$stableKey","download_pending_queue":
        {"stable_key":"$stableKey","name":"Pending","artist":"Artist","queue_order":3}}
    """.trimIndent()

    private suspend fun markCleared(key: String) = database.syncMetadataDao().upsertMigrationMetadata(
        MigrationMetadataEntity(key = key, value = DownloadLegacyStorageAccess.USER_CLEARED_STATE, updatedAt = 1L)
    )

    private suspend fun clearState() {
        state.operationId?.let { ManagedLibraryProcessingCoordinator.complete(context, it) }
        processingPreferences().edit().clear().commit()
    }

    private fun processingPreferences() =
        context.getSharedPreferences("managed_library_processing", Context.MODE_PRIVATE)

    /** 写入后立刻清掉也算一次，用户恰好在那时退出，状态照样会留给下次启动 */
    private class StateWrites(base: Context) : ContextWrapper(base) {
        val count = AtomicInteger()

        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val preferences = super.getSharedPreferences(name, mode)
            if (name != "managed_library_processing") return preferences
            return object : SharedPreferences by preferences {
                override fun edit(): SharedPreferences.Editor {
                    count.incrementAndGet()
                    return preferences.edit()
                }
            }
        }
    }

    private companion object {
        const val BUSY_DATABASE_MS = 500L
    }
}
