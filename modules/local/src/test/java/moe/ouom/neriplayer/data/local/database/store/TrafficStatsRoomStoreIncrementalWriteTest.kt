package moe.ouom.neriplayer.data.local.database.store

import android.app.Application
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.database.dao.stats.TrafficStatsDao
import moe.ouom.neriplayer.data.local.database.entity.MigrationMetadataEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.TrafficStatsBucketEntity
import moe.ouom.neriplayer.data.local.database.store.TrafficStatsRoomStore.Companion.CUTOVER_STATE_METADATA_KEY
import moe.ouom.neriplayer.data.local.database.store.TrafficStatsRoomStore.Companion.IMPORT_SCHEMA_METADATA_KEY
import moe.ouom.neriplayer.data.local.database.store.TrafficStatsRoomStore.Companion.LEGACY_JSON_STATE
import moe.ouom.neriplayer.data.local.database.store.TrafficStatsRoomStore.Companion.ROOM_PRIMARY_STATE
import moe.ouom.neriplayer.data.model.traffic.TrafficStatsBucket
import moe.ouom.neriplayer.data.traffic.TrafficStatsRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.CALLS_REAL_METHODS
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.Mockito.withSettings

@OptIn(ExperimentalCoroutinesApi::class)
class TrafficStatsRoomStoreIncrementalWriteTest {
    @get:Rule val temporary = TemporaryFolder()
    private val room = InlineTransactionDatabase()
    private val traffic = InMemoryTrafficStatsDao()
    private val store = TrafficStatsRoomStore(room.database)

    init {
        doReturn(traffic).`when`(room.database).trafficStatsDao()
    }

    @Test
    fun `buckets are read from room only once an import promoted it`() = runTest {
        assertNull(store.readIfRoomPrimary())
        store.markLegacyJsonPrimary(now = 3)
        assertEquals(MigrationMetadataEntity(CUTOVER_STATE_METADATA_KEY, LEGACY_JSON_STATE, 3), room.metadata.rows[CUTOVER_STATE_METADATA_KEY])
        assertNull(store.readIfRoomPrimary())

        store.importLegacyAndPromote(listOf(secondDay, firstDay), now = 4)

        assertEquals(listOf(firstDay, secondDay), store.readIfRoomPrimary())
        assertEquals(MigrationMetadataEntity(CUTOVER_STATE_METADATA_KEY, ROOM_PRIMARY_STATE, 4), room.metadata.rows[CUTOVER_STATE_METADATA_KEY])
        assertEquals(MigrationMetadataEntity(IMPORT_SCHEMA_METADATA_KEY, "1", 4), room.metadata.rows[IMPORT_SCHEMA_METADATA_KEY])
    }

    @Test
    fun `incremental writes only replace the days that changed`() = runTest {
        val thirdDay = TrafficStatsBucket(dayStartAt = 3 * DAY, mobileBytes = 70, requestCount = 1)
        store.replaceAll(listOf(firstDay, secondDay), now = 1)
        val grown = secondDay.copy(wifiBytes = 900, requestCount = 6)

        store.writeIncremental(listOf(firstDay, secondDay), listOf(grown, thirdDay), now = 2)

        assertEquals(listOf(listOf(DAY, 2 * DAY, 3 * DAY)), traffic.deletions)
        assertEquals(listOf(grown, thirdDay), store.readIfRoomPrimary())
        assertEquals(
            TrafficStatsBucketEntity(2 * DAY, 900, 20, 0, 300, 40, 50, 6, 2),
            traffic.getAll().first()
        )
        assertEquals(MigrationMetadataEntity(CUTOVER_STATE_METADATA_KEY, ROOM_PRIMARY_STATE, 2), room.metadata.rows[CUTOVER_STATE_METADATA_KEY])
    }

    @Test
    fun `clearing drops every bucket but keeps room primary`() = runTest {
        store.replaceAll(listOf(firstDay), now = 1)

        store.clear(now = 5)

        assertEquals(emptyList<TrafficStatsBucket>(), store.readIfRoomPrimary())
        assertEquals(MigrationMetadataEntity(CUTOVER_STATE_METADATA_KEY, ROOM_PRIMARY_STATE, 5), room.metadata.rows[CUTOVER_STATE_METADATA_KEY])
        assertEquals(listOf("begin", "commit", "end", "begin", "commit", "end"), room.transactionLog)
    }

    @Test
    fun `traffic resumes after a cancelled Room write that rolled back`() {
        assertTrafficResumesAfterCancellation(committedBeforeCancellation = false)
    }

    @Test
    fun `traffic resumes after a cancelled Room write that already committed`() {
        assertTrafficResumesAfterCancellation(committedBeforeCancellation = true)
    }

    private fun assertTrafficResumesAfterCancellation(committedBeforeCancellation: Boolean) = runTest {
        store.replaceAll(listOf(firstDay), now = 1)
        val cancellingStore = mock(TrafficStatsRoomStore::class.java,
            withSettings().useConstructor(room.database).defaultAnswer(CALLS_REAL_METHODS))
        var cancellationPending = true
        doAnswer { invocation ->
            if (cancellationPending) {
                cancellationPending = false
                if (committedBeforeCancellation) runBlocking {
                    store.writeIncremental(invocation.getArgument(0), invocation.getArgument(1))
                }
                throw CancellationException("traffic write cancelled")
            }
            invocation.callRealMethod()
        }.`when`(cancellingStore).writeIncremental(anyList(), anyList(), anyLong())
        val app = mock(Application::class.java).also {
            `when`(it.filesDir).thenReturn(temporary.newFolder())
            `when`(it.applicationContext).thenReturn(it)
        }
        val clock = AtomicLong(1_800_000_000_000L)
        val repository = TrafficStatsRepository(app, cancellingStore, backgroundScope, clock::get)
        runCurrent()
        repository.recordCacheHitBytes(10)
        runCurrent()
        advanceTimeBy(5_000)
        runCurrent()

        repository.clearAll()
        runCurrent()
        clock.addAndGet(DAY)
        repository.recordCacheHitBytes(7)
        runCurrent()
        advanceTimeBy(5_000)
        runCurrent()

        val restarted = TrafficStatsRepository(app, store, backgroundScope, clock::get)
        runCurrent()
        assertEquals(listOf(7L), restarted.dailyStatsFlow.value.map(TrafficStatsBucket::cacheHitBytes))
        assertEquals(1, restarted.dailyStatsFlow.value.single().cacheHitCount)
    }

    private companion object {
        const val DAY = 86_400_000L
        val firstDay = TrafficStatsBucket(dayStartAt = DAY, wifiBytes = 100, mobileBytes = 10, playbackNetworkBytes = 80, requestCount = 2)
        val secondDay = TrafficStatsBucket(
            dayStartAt = 2 * DAY,
            wifiBytes = 500,
            mobileBytes = 20,
            playbackNetworkBytes = 300,
            downloadNetworkBytes = 40,
            cacheHitBytes = 50,
            requestCount = 4,
            cacheHitCount = 2
        )
    }
}

private class InMemoryTrafficStatsDao : TrafficStatsDao {
    private val rows = linkedMapOf<Long, TrafficStatsBucketEntity>()
    val deletions = mutableListOf<List<Long>>()

    override suspend fun getAll() = rows.values.sortedBy { it.dayStartAt }

    override suspend fun upsert(buckets: List<TrafficStatsBucketEntity>) {
        buckets.forEach { rows[it.dayStartAt] = it }
    }

    override suspend fun delete(dayStartAt: List<Long>) {
        deletions.add(dayStartAt)
        dayStartAt.forEach(rows::remove)
    }

    override suspend fun deleteAll() = rows.clear()
}
