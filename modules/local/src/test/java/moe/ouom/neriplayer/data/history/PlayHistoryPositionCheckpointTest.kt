@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package moe.ouom.neriplayer.data.history

import android.content.Context
import java.io.Closeable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.database.store.InMemoryPlayHistoryDao
import moe.ouom.neriplayer.data.local.database.store.InlineTransactionDatabase
import moe.ouom.neriplayer.data.local.database.store.PlayHistoryRoomStore
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.history.PlayedEntry
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.data.sync.store.preferences.PlayHistorySyncPreferences
import moe.ouom.neriplayer.data.sync.store.preferences.PlayHistoryUpdateMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class PlayHistoryPositionCheckpointTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val room = InlineTransactionDatabase()
    private val rows = InMemoryPlayHistoryDao()
    private val store = PlayHistoryRoomStore(room.database)

    @Before
    fun seedHistory() {
        doReturn(rows).`when`(room.database).playHistoryDao()
        runBlocking { store.replaceAll(listOf(entry(2), entry(1))) }
        rows.upserts.clear()
    }

    @Test
    fun `a playing tick saves the position without touching the list or the sync preferences`() = runTest {
        Fixture(this).use { fixture ->
            val listed = fixture.repository.historyFlow.value

            fixture.checkpoint(2, 60_000L, now = 10L)
            fixture.checkpoint(2, 75_000L, now = 25L)

            assertSame(listed, fixture.repository.historyFlow.value)
            assertTrue(rows.upserts.isEmpty())
            verify(fixture.storage, never()).markSyncMutation()
            verify(fixture.storage, never())
                .removeRecentPlayDeletion(any(SongIdentity::class.java) ?: SongIdentity(0L, "", null))
            assertEquals(75_000L, fixture.repository.rememberedPlaybackPosition(song(2)))
            assertEquals(listOf(75_000L, 0L), fixture.repository.syncSnapshot().map { it.resumePositionMs })
        }
        // 进程这时被杀，重新打开读到的就是最后一次记录
        Fixture(this).use { restarted ->
            assertEquals(75_000L, restarted.repository.rememberedPlaybackPosition(song(2)))
            assertEquals(listOf(25L, 1L), restarted.repository.syncSnapshot().map { it.playedAt })
        }
    }

    @Test
    fun `a whole list can be looked up at once and matches asking one by one`() = runTest {
        Fixture(this).use { fixture ->
            fixture.checkpoint(2, 60_000L, now = 10L)

            val positionOf = fixture.repository.rememberedPlaybackPositions()

            val songs = (1L..3L).map(::song)
            assertEquals(listOf(0L, 60_000L, 0L), songs.map(positionOf))
            assertEquals(songs.map(fixture.repository::rememberedPlaybackPosition), songs.map(positionOf))
        }
    }

    @Test
    fun `pausing after playing ticks still publishes and records a sync change`() = runTest {
        Fixture(this).use { fixture ->
            fixture.checkpoint(2, 60_000L, now = 10L)

            fixture.repository.updateRememberedPlaybackPosition(song(2), 61_000L, now = 11L)
            runCurrent()

            val expected = listOf(entry(2).copy(resumePositionMs = 61_000L, playedAt = 11L), entry(1))
            assertEquals(expected, fixture.repository.historyFlow.value)
            assertEquals(expected, fixture.repository.syncSnapshot())
            assertEquals(expected, store.readIfRoomPrimary())
            verify(fixture.storage).markSyncMutation()
        }
    }

    @Test
    fun `playing another song keeps the last ticked position of the previous one`() = runTest {
        Fixture(this).use { fixture ->
            fixture.checkpoint(2, 60_000L, now = 10L)

            fixture.repository.record(song(1), now = 12L)
            runCurrent()

            val expected = listOf(entry(1).copy(playedAt = 12L), entry(2).copy(resumePositionMs = 60_000L, playedAt = 10L))
            assertEquals(expected, fixture.repository.syncSnapshot())
            assertEquals(expected, store.readIfRoomPrimary())
            assertEquals(60_000L, fixture.repository.rememberedPlaybackPosition(song(2)))
        }
    }

    @Test
    fun `a tick after a sync snapshot invalidates it once so the merge cannot restore an older position`() = runTest {
        Fixture(this).use { fixture ->
            fixture.checkpoint(2, 60_000L, now = 10L)
            fixture.repository.syncSnapshot()
            verify(fixture.storage, never()).markSyncMutation()

            fixture.checkpoint(2, 75_000L, now = 25L)
            fixture.checkpoint(2, 90_000L, now = 40L)

            verify(fixture.storage, times(1)).markSyncMutation()
            assertEquals(90_000L, fixture.repository.historyWithLatestPosition().first().resumePositionMs)
        }
    }

    @Test
    fun `a song that is new, renamed or not on top is saved in full`() = runTest {
        Fixture(this).use { fixture ->
            fixture.checkpoint(1, 60_000L, now = 10L)
            assertEquals(listOf(1L, 2L), fixture.repository.historyFlow.value.map { it.id })

            fixture.checkpoint(3, 70_000L, now = 20L)
            assertEquals(listOf(3L, 1L, 2L), fixture.repository.historyFlow.value.map { it.id })

            fixture.repository.checkpointRememberedPlaybackPosition(song(3).copy(name = "renamed"), 80_000L, now = 30L)
            runCurrent()
            assertEquals("renamed", fixture.repository.historyFlow.value.first().name)
            assertEquals(80_000L, fixture.repository.historyFlow.value.first().resumePositionMs)
            assertEquals(fixture.repository.historyFlow.value, store.readIfRoomPrimary())
        }
    }

    @Test
    fun `ticks of a song a mod holds back keep the position but not a new time`() = runTest {
        Fixture(this).use { fixture ->
            val play = fixture.repository.withhold(song(2))
            fixture.checkpoint(2, 60_000L, now = 10L)
            fixture.checkpoint(2, 75_000L, now = 25L)

            val held = listOf(entry(2).copy(resumePositionMs = 75_000L), entry(1))
            assertEquals(held, fixture.repository.syncSnapshot())
            assertEquals(held, store.readIfRoomPrimary())

            fixture.repository.withhold(song(3))
            fixture.checkpoint(3, 5_000L, now = 26L)
            assertEquals("a new song stays out", held, fixture.repository.syncSnapshot())

            fixture.repository.record(song(2), now = 30L, withheldPlay = play)
            fixture.checkpoint(2, 90_000L, now = 40L)
            assertEquals(listOf(40L, 1L), fixture.repository.syncSnapshot().map { it.playedAt })
            assertEquals(90_000L, fixture.repository.rememberedPlaybackPosition(song(2)))
        }
    }

    @Test
    fun `a tick of a song that is ahead of the clock still saves only its row, with a later time`() = runTest {
        Fixture(this).use { fixture ->
            val ahead = System.currentTimeMillis() + 3_600_000L
            fixture.repository.record(song(2), now = ahead)
            runCurrent()
            val listed = fixture.repository.historyFlow.value

            fixture.checkpoint(2, 60_000L, now = System.currentTimeMillis())
            fixture.checkpoint(2, 20_000L, now = System.currentTimeMillis())

            assertSame(listed, fixture.repository.historyFlow.value)
            val saved = fixture.repository.syncSnapshot().first()
            assertEquals(ahead + 2 to 20_000L, saved.playedAt to saved.resumePositionMs)
        }
    }

    @Test
    fun `a row missing from the database is written again in full`() = runTest {
        Fixture(this).use { fixture ->
            rows.deleteAll()

            fixture.checkpoint(2, 60_000L, now = 10L)

            assertEquals(60_000L, store.readIfRoomPrimary()?.single()?.resumePositionMs)
            assertEquals(60_000L, fixture.repository.rememberedPlaybackPosition(song(2)))
        }
    }

    @Test
    fun `a list finds its most recently played song by identity`() = runTest {
        Fixture(this).use { fixture ->
            fixture.checkpoint(2, 60_000L, now = 10L)
            fixture.checkpoint(1, 30_000L, now = 20L)

            val songs = listOf(song(3), song(1), song(2))
            assertEquals(
                LastPlayedInList(song(1), playedAt = 20L),
                fixture.repository.lastPlayedAmong(songs)
            )
            assertEquals(
                LastPlayedInList(song(2), playedAt = 10L),
                fixture.repository.lastPlayedAmong(listOf(song(3), song(2)))
            )
            assertNull("a song with the same id but another album is not the played one", fixture.repository.lastPlayedAmong(listOf(song(1).copy(album = "other"))))
            assertNull(fixture.repository.lastPlayedAmong(listOf(song(9))))
            assertNull(fixture.repository.lastPlayedAmong(emptyList()))
        }
    }

    @Test
    fun `an older song does not stand in for one that is still to load`() = runTest {
        Fixture(this).use { fixture ->
            fixture.checkpoint(1, 30_000L, now = 10L)
            fixture.checkpoint(12, 60_000L, now = 20L)
            fixture.checkpoint(30, 60_000L, now = 30L)

            val belongsHere = { song: SongItem -> song.id < 20L }
            assertNull("song 12 comes with the next page", fixture.repository.lastPlayedAmong(listOf(song(1), song(2)), toCome = belongsHere))
            assertEquals(
                LastPlayedInList(song(12), playedAt = 20L),
                fixture.repository.lastPlayedAmong(listOf(song(1), song(2), song(12)), toCome = belongsHere)
            )
        }
    }

    @Test
    fun `a list whose rows stand for more than one song says which row was played`() = runTest {
        Fixture(this).use { fixture ->
            fixture.checkpoint(1, 30_000L, now = 10L)
            fixture.checkpoint(12, 60_000L, now = 20L)

            val rows = listOf(song(1), song(2))
            val byLastDigit = { song: SongItem -> song.id % 10 }
            assertEquals(
                "song 12 belongs to the row of song 2",
                LastPlayedInList(song(2), playedAt = 20L, whole = false), fixture.repository.lastPlayedAmong(rows, byLastDigit)
            )
            assertEquals(
                "songs without a row key are matched as they are",
                LastPlayedInList(song(1), playedAt = 10L), fixture.repository.lastPlayedAmong(rows, rowKey = { null })
            )
        }
    }

    private fun entry(id: Long) = song(id).toPlayedEntry(now = id)

    private fun song(id: Long) = SongItem(
        id = id, name = "song $id", artist = "artist", album = "netease", albumId = 1L,
        durationMs = 1_800_000L, coverUrl = null
    )

    private inner class Fixture(private val testScope: TestScope) : Closeable {
        val storage: SecureTokenStorage = mock(SecureTokenStorage::class.java)
        private val scope = CoroutineScope(
            SupervisorJob(testScope.backgroundScope.coroutineContext[Job]) + StandardTestDispatcher(testScope.testScheduler)
        )
        val repository: PlayHistoryRepository

        init {
            val context = mock(Context::class.java)
            `when`(context.applicationContext).thenReturn(context)
            `when`(context.filesDir).thenReturn(temporary.root)
            val preferences = mock(PlayHistorySyncPreferences::class.java)
            `when`(preferences.getUpdateMode(null)).thenReturn(PlayHistoryUpdateMode.EVERY_30_MINUTES)
            repository = PlayHistoryRepository.createForTest(
                context,
                store,
                storageFactory = { storage },
                syncPreferencesFactory = { preferences }
            )
            runBlocking { repository.awaitInitialLoad() }
            repository.replaceScopeForTest(scope).cancel()
            repository.setLastBatchSyncTimeForTest(System.currentTimeMillis())
        }

        fun checkpoint(id: Long, positionMs: Long, now: Long) {
            repository.checkpointRememberedPlaybackPosition(song(id), positionMs, now)
            testScope.runCurrent()
        }

        override fun close() {
            scope.cancel()
        }
    }
}
