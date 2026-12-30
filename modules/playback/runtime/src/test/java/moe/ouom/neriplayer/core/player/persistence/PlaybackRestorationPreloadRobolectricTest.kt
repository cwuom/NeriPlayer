package moe.ouom.neriplayer.core.player.persistence

import android.app.Application
import android.os.Looper
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackHeartbeatTest
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatMode
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueNavigationOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.core.player.session.PlayerQueueSessionBindings
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PersistedPlaybackState
import moe.ouom.neriplayer.data.model.playback.PersistedSongItem
import moe.ouom.neriplayer.data.model.playback.PersistedState
import moe.ouom.neriplayer.data.model.sync.SyncSong
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], manifest = Config.NONE)
class PlaybackRestorationPreloadRobolectricTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val reads = CopyOnWriteArrayList<Pair<String, Thread>>()
    private lateinit var database: NeriUserDataDatabase
    private lateinit var store: PlaybackQueueRoomStore
    private lateinit var stateFile: File
    private lateinit var playbackFile: File

    @Before
    fun setUp() {
        stateFile = File(temporary.root, "last_playlist.json")
        playbackFile = File(temporary.root, "last_playback_state.json")
        database = Room.inMemoryDatabaseBuilder(app, NeriUserDataDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCallback(Dispatchers.Unconfined, RoomDatabase.QueryCallback { sql, args ->
                val query = sql.trimStart()
                if (query.startsWith("SELECT", ignoreCase = true) &&
                    ((query.contains("migration_metadata", ignoreCase = true) &&
                        args.contains(PlaybackQueueRoomStore.CUTOVER_STATE_METADATA_KEY)) ||
                        query.contains("playback_queue_state", ignoreCase = true) ||
                        query.contains("playback_queue_song", ignoreCase = true))
                ) {
                    reads += query to Thread.currentThread()
                }
            }).build()
        database.openHelper.writableDatabase
        store = PlaybackQueueRoomStore(database)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `fresh empty preload does not synchronously read storage again on main`() {
        assertEmptyPreloadDoesNotReadAgain(roomPrimary = false)
    }

    @Test
    fun `cleared room primary preload does not synchronously read storage again on main`() {
        assertEmptyPreloadDoesNotReadAgain(roomPrimary = true)
    }

    @Test
    fun `unprovided preload retains synchronous fallback and completes its reads before returning to main`() {
        val caller = Thread.currentThread()
        assertSame(Looper.getMainLooper(), Looper.myLooper())
        var fallbackCalls = 0
        var appliedSnapshots = 0

        completeInitialRestoration(
            restorationPreload = RestoredPlayerStatePreload.NeedsFallback,
            applySnapshot = { appliedSnapshots += 1 },
            restoreState = {
                fallbackCalls += 1
                readFallback()
            }
        )

        assertSame(caller, Thread.currentThread())
        assertSame(Looper.getMainLooper(), Looper.myLooper())
        assertEquals(1, fallbackCalls)
        assertEquals(0, appliedSnapshots)
        assertFalse("the real fallback must execute Room SELECTs", reads.isEmpty())
        assertTrue("the main caller synchronously waits for IO reads", reads.all { it.second !== caller })
    }

    private fun assertEmptyPreloadDoesNotReadAgain(roomPrimary: Boolean) {
        if (roomPrimary) runBlocking { store.clear(now = 10L) }
        reads.clear()
        assertFalse(stateFile.exists())
        assertFalse(playbackFile.exists())
        val restored = preload()
        assertEquals(RestoredPlayerStatePreload.Completed(null), restored)
        val preloadReads = reads.size
        assertTrue("the preload must execute real Room SELECTs", preloadReads > 0)
        assertSame(Looper.getMainLooper(), Looper.myLooper())
        var fallbackCalls = 0
        var appliedSnapshots = 0

        completeInitialRestoration(
            restorationPreload = restored,
            applySnapshot = { appliedSnapshots += 1 },
            restoreState = {
                fallbackCalls += 1
                readFallback()
            }
        )

        println("empty-preload roomPrimary=$roomPrimary preloadReads=$preloadReads totalReads=${reads.size}")
        assertEquals("successful empty preload must not read Room a second time", preloadReads, reads.size)
        assertEquals(0, fallbackCalls)
        assertEquals(0, appliedSnapshots)
    }

    private fun readFallback() = loadRestoredStateSnapshot(
        app = app,
        stateFile = stateFile,
        playbackStateFile = playbackFile,
        keepLastPlaybackProgressEnabled = true,
        keepPlaybackModeStateEnabled = true,
        createRoomStore = { store }
    )

    private fun preload(
        readLyricOverrides: (Set<String>) -> List<SyncSong> = { emptyList() },
        createRoomStore: () -> PlaybackQueueRoomStore = { store }
    ) = runBlocking {
        preloadRestoredPlayerState(
            app = app,
            keepLastPlaybackProgressEnabled = true,
            keepPlaybackModeStateEnabled = true,
            startupStateFile = stateFile,
            startupPlaybackStateFile = playbackFile,
            createRoomStore = createRoomStore,
            readLyricOverrides = readLyricOverrides
        )
    }

    @Test
    fun `orphan playback file retains fallback even without a queue file`() {
        playbackFile.writeText("null")

        assertNeedsFallback(preload())
    }

    @Test
    fun `malformed and null legacy queues retain fallback`() {
        listOf("null", "[1,2]", "{", "{\"playlist\":null,\"index\":0}").forEach { json ->
            stateFile.writeText(json)

            assertNeedsFallback(preload())
        }
    }

    @Test
    fun `room queue read failure cannot be classified as a successful empty preload`() {
        runBlocking { store.clear(now = 10L) }
        database.openHelper.writableDatabase.execSQL("DROP TABLE playback_queue_state")

        assertNeedsFallback(preload())
    }

    @Test
    fun `room marker read failure cannot be classified as a successful empty preload`() {
        database.openHelper.writableDatabase.execSQL("DROP TABLE migration_metadata")

        assertNeedsFallback(preload())
    }

    @Test
    fun `valid legacy queue still applies when room read and import fail`() {
        runBlocking { store.clear(now = 10L) }
        database.openHelper.writableDatabase.execSQL("DROP TABLE playback_queue_state")
        stateFile.writeText(Gson().toJson(queue()))

        val snapshot = assertCompletedSnapshot(preload())

        assertEquals(listOf(11L), snapshot.playlist.map { it.id })
        assertEquals(1_500L, snapshot.resumePositionMs)
        assertEquals(2, snapshot.repeatMode)
    }

    @Test
    fun `valid legacy queue still applies when room marker and import fail`() {
        database.openHelper.writableDatabase.execSQL("DROP TABLE migration_metadata")
        stateFile.writeText(Gson().toJson(queue()))

        assertEquals(11L, assertCompletedSnapshot(preload()).playlist.single().id)
    }

    @Test
    fun `damaged playback overlay preserves the valid legacy queue snapshot`() {
        stateFile.writeText(Gson().toJson(queue()))
        playbackFile.writeText("[1,2]")

        assertEquals(1_500L, assertCompletedSnapshot(preload()).resumePositionMs)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `room restores only recommendations still owned after a playback update`() = runTest {
        val first = PlaybackHeartbeatTest.Fixture(this)
        val original = listOf(first.seed, first.seed.copy(id = 5L))
        first.queue.publish(original, 0)
        val manual = first.candidate.copy(id = 4L)
        first.owner.setHeartbeatMode(HeartbeatMode.ON)
        first.selected.complete(listOf(first.candidate, first.candidate.copy(id = 3L), manual))
        runCurrent()
        val state = PersistedState(
            playlist = first.queue.snapshot().playlist.map { it.toPersistedSongItem() },
            index = 0,
            heartbeatMode = first.owner.heartbeatMode,
            heartbeatInsertedKeys = first.owner.heartbeatInsertedKeysSnapshot()
        )
        store.replaceSnapshot(state)
        val full = assertCompletedSnapshot(preload())
        assertEquals(HeartbeatMode.ON, full.heartbeatMode)
        assertEquals(listOf("netease:2", "netease:3", "netease:4"), full.heartbeatInsertedKeys)

        first.owner.releaseHeartbeatOwnership(manual)
        val progress = state.toPlaybackState().copy(
            index = 1, positionMs = 3_000L, heartbeatInsertedKeys = first.owner.heartbeatInsertedKeysSnapshot()
        )
        store.updatePlaybackState(progress, null, 20L)
        val restored = assertCompletedSnapshot(preload(createRoomStore = { PlaybackQueueRoomStore(database) }))
        assertEquals(HeartbeatMode.ON, restored.heartbeatMode)
        assertEquals(listOf("netease:2", "netease:3"), restored.heartbeatInsertedKeys)
        assertEquals(3_000L, restored.resumePositionMs)
        val restarted = PlaybackHeartbeatTest.Fixture(this)
        restarted.queue.publish(restored.playlist, restored.currentIndex)
        restarted.nowPlaying.publishCurrentSong(restored.playlist[restored.currentIndex])
        restarted.owner.restoreHeartbeatModeFromState(restored.heartbeatMode, restored.heartbeatInsertedKeys)
        restarted.owner.setHeartbeatMode(HeartbeatMode.OFF)
        assertEquals(listOf(1L, 2L, 4L, 5L), restarted.queue.snapshot().playlist.map { it.id })
        assertEquals(1, restarted.queue.snapshot().currentIndex)

        val dao = database.playbackQueueDao()
        dao.upsertState(requireNotNull(dao.getState()).copy(heartbeatInsertedKeysJson = "["))
        val damaged = assertCompletedSnapshot(preload())
        assertEquals(restored.playlist, damaged.playlist)
        assertTrue(damaged.heartbeatInsertedKeys.isEmpty())

        val replacement = listOf(first.candidate.copy(id = 3L))
        first.owner.onQueueReplacing(replacement, PlaybackCommandSource.LOCAL)
        store.replaceSnapshot(state.copy(
            playlist = replacement.map { it.toPersistedSongItem() }, heartbeatMode = first.owner.heartbeatMode,
            heartbeatInsertedKeys = first.owner.heartbeatInsertedKeysSnapshot()
        ))
        val replaced = assertCompletedSnapshot(preload())
        assertEquals(HeartbeatMode.OFF, replaced.heartbeatMode)
        assertTrue(replaced.heartbeatInsertedKeys.isEmpty())
        store.clear()
        assertEquals(RestoredPlayerStatePreload.Completed(null), preload())
    }

    @Test
    fun `legacy and room keep the selected occurrence and its next song`() {
        val songs = listOf(11L, 12L, 11L, 13L).map { id ->
            queue().playlist.single().copy(id = id, audioId = id.toString())
        }
        val state = queue().copy(playlist = songs, index = 2)
        stateFile.writeText(Gson().toJson(state))
        val legacy = assertCompletedSnapshot(preload())
        assertTrue(stateFile.delete())
        val room = assertCompletedSnapshot(preload())
        for (snapshot in listOf(legacy, room)) {
            assertEquals(2, snapshot.currentIndex)
            assertEquals(1_500L, snapshot.resumePositionMs)
            val next = PlayerQueueNavigationOwner.nextStep(
                snapshot.playlist.size, snapshot.currentIndex, snapshot.repeatMode, force = false
            )
            assertEquals(13L, snapshot.playlist[requireNotNull(next).index].id)
        }
        for (index in listOf(-1, songs.size)) {
            runBlocking { store.replaceSnapshot(state.copy(index = index)) }
            assertEquals(0, assertCompletedSnapshot(preload()).currentIndex)
        }
    }

    @Test
    fun `turning shuffle off after a restart finds the playing copy of a repeated song`() {
        val original = listOf(11L, 12L, 11L, 13L).map { id ->
            queue().playlist.single().copy(id = id, audioId = id.toString())
        }
        val shuffled = listOf(original[2], original[3], original[1], original[0])
        for ((playing, position) in listOf(0 to 2, 3 to 0, 1 to 3)) {
            runBlocking {
                store.replaceSnapshot(queue().copy(
                    playlist = shuffled, index = playing, shuffleEnabled = true,
                    shuffleRestorePlaylist = original, shuffleRestoreIndex = position
                ))
            }
            val snapshot = assertCompletedSnapshot(preload())
            val queue = PlayerQueueStateStore(AppQueueSongIdentity)
            PlayerQueueSessionBindings(queue).restore(snapshot)
            assertEquals(position, PlaybackStatePersistenceSnapshot(
                queue.sessionSnapshot(), PersistedPlaybackState(playing), keepShuffleMode = true
            ).shuffleRestoreIndex)
            queue.setLocalShuffle(false, snapshot.playlist[playing])
            assertEquals(listOf(11L, 12L, 11L, 13L), queue.snapshot().playlist.map { it.id })
            assertEquals(position, queue.snapshot().currentIndex)
        }
    }

    @Test
    fun `a length found after a restart does not move the playing copy when shuffle is turned off`() {
        val original = listOf(11L, 12L, 11L, 13L).map { id ->
            queue().playlist.single().copy(id = id, audioId = id.toString(), durationMs = 0L)
        }
        val shuffled = listOf(original[0], original[3], original[1], original[2])
        for ((playing, position) in listOf(0 to 0, 0 to 2, 3 to 0, 3 to 2)) {
            runBlocking {
                store.replaceSnapshot(queue().copy(
                    playlist = shuffled, index = playing, shuffleEnabled = true,
                    shuffleRestorePlaylist = original, shuffleRestoreIndex = position
                ))
            }
            val queue = PlayerQueueStateStore(AppQueueSongIdentity)
            PlayerQueueSessionBindings(queue).restore(assertCompletedSnapshot(preload()))

            val measured = queue.updateSongMatching(queue.snapshot().playlist[playing]) { it.copy(durationMs = 180_000L) }

            assertEquals("the place saved for the next restart", position, PlaybackStatePersistenceSnapshot(
                queue.sessionSnapshot(), PersistedPlaybackState(playing), keepShuffleMode = true
            ).shuffleRestoreIndex)
            queue.setLocalShuffle(false, measured)
            assertEquals(listOf(11L, 12L, 11L, 13L), queue.snapshot().playlist.map { it.id })
            assertEquals("row $playing was at $position", position, queue.snapshot().currentIndex)
        }
    }

    @Test
    fun `a length found before a restart does not move the playing copy when shuffle is turned off`() {
        val songs = listOf(11L to 0L, 12L to 9_000L, 11L to 180_000L, 13L to 9_000L).map { (id, length) ->
            queue().playlist.single().copy(id = id, audioId = id.toString(), durationMs = length).toSongItem()
        }
        for (position in listOf(0, 2)) {
            val before = PlayerQueueStateStore(AppQueueSongIdentity)
            before.publish(songs, position)
            before.setLocalShuffle(true, songs[position]) { it.reverse() }
            before.updateSongMatching(songs[position]) { if (it.durationMs <= 0L) it.copy(durationMs = 180_000L) else null }
            runBlocking {
                store.replaceSnapshot(PlaybackStatePersistenceSnapshot(
                    before.sessionSnapshot(), PersistedPlaybackState(0), keepShuffleMode = true
                ).toPersistedState())
            }

            val queue = PlayerQueueStateStore(AppQueueSongIdentity)
            PlayerQueueSessionBindings(queue).restore(assertCompletedSnapshot(preload()))
            queue.setLocalShuffle(false, queue.snapshot().playlist[0])

            assertEquals(listOf(11L, 12L, 11L, 13L), queue.snapshot().playlist.map { it.id })
            assertEquals("the playing copy was at $position", position, queue.snapshot().currentIndex)
        }
    }

    @Test
    fun `persisted empty queue remains a snapshot with its playback mode`() {
        runBlocking { store.replaceSnapshot(queue().copy(playlist = emptyList(), index = -1), now = 10L) }

        val snapshot = assertCompletedSnapshot(preload())

        assertTrue(snapshot.playlist.isEmpty())
        assertEquals(-1, snapshot.currentIndex)
        assertEquals(2, snapshot.repeatMode)
    }

    @Test
    fun `nonempty room queue keeps its progress and applies only once without rereading storage`() {
        runBlocking { store.replaceSnapshot(queue(), now = 10L) }

        val snapshot = assertCompletedSnapshot(preload())

        assertEquals(11L, snapshot.playlist.single().id)
        assertEquals(1_500L, snapshot.resumePositionMs)
        assertEquals(HeartbeatMode.OFF, snapshot.heartbeatMode)
        assertTrue(snapshot.heartbeatInsertedKeys.isEmpty())
    }

    @Test
    fun `projection failure retains fallback instead of reporting a completed empty preload`() {
        runBlocking { store.replaceSnapshot(queue(), now = 10L) }

        val preload = preload(readLyricOverrides = { throw IllegalStateException("projection fixture") })

        assertSame(RestoredPlayerStatePreload.NeedsFallback, preload)
        var fallbackCalls = 0
        completeInitialRestoration(preload, { throw AssertionError("must not apply") }, { fallbackCalls += 1 })
        assertEquals(1, fallbackCalls)
    }

    @Test
    fun `database creation failure preserves its type message and original cause instead of becoming fallback`() {
        val failure = IllegalStateException("database construction fixture")

        val thrown = runCatching { preload(createRoomStore = { throw failure }) }.exceptionOrNull()

        assertEquals(failure.javaClass, thrown?.javaClass)
        assertEquals(failure.message, thrown?.message)
        assertTrue("coroutine exception recovery must preserve the original database failure",
            generateSequence(thrown) { it.cause }.any { it === failure })
    }

    @Test
    fun `projection cancellation propagates without applying or falling back`() {
        runBlocking { store.replaceSnapshot(queue(), now = 10L) }
        val cancellation = CancellationException("projection cancellation fixture")
        var completed = false

        val thrown = runCatching {
            val preload = preload(readLyricOverrides = { throw cancellation })
            completed = true
            completeInitialRestoration(preload, { throw AssertionError("must not apply") },
                { throw AssertionError("must not fall back") })
        }.exceptionOrNull()

        assertTrue(thrown is CancellationException)
        assertFalse(completed)
    }

    @Test
    fun `an already cancelled preload does not create its database or enter a restoration branch`() {
        val cancelledJob = Job().apply { cancel() }
        var databaseCreations = 0
        var completed = false

        val thrown = runCatching {
            runBlocking {
                withContext(cancelledJob) {
                    val preload = preloadRestoredPlayerState(
                        app, true, true, stateFile, playbackFile,
                        createRoomStore = { databaseCreations += 1; store }
                    )
                    completed = true
                    completeInitialRestoration(preload, { throw AssertionError("must not apply") },
                        { throw AssertionError("must not fall back") })
                }
            }
        }.exceptionOrNull()

        assertTrue(thrown is CancellationException)
        assertEquals(0, databaseCreations)
        assertFalse(completed)
    }

    private fun assertNeedsFallback(preload: RestoredPlayerStatePreload) {
        assertSame(RestoredPlayerStatePreload.NeedsFallback, preload)
        var fallbackCalls = 0
        var appliedSnapshots = 0
        completeInitialRestoration(
            preload,
            applySnapshot = { appliedSnapshots += 1 },
            restoreState = { fallbackCalls += 1; readFallback() }
        )
        assertEquals(1, fallbackCalls)
        assertEquals(0, appliedSnapshots)
    }

    private fun assertCompletedSnapshot(preload: RestoredPlayerStatePreload): RestoredPlayerStateSnapshot {
        assertTrue(preload is RestoredPlayerStatePreload.Completed)
        val expected = requireNotNull((preload as? RestoredPlayerStatePreload.Completed)?.snapshot)
        val before = reads.size
        val applied = mutableListOf<RestoredPlayerStateSnapshot>()
        completeInitialRestoration(preload, { applied += it }, { throw AssertionError("must not reread storage") })
        assertEquals(before, reads.size)
        assertEquals(1, applied.size)
        assertSame(expected, applied.single())
        return applied.single()
    }

    private fun queue() = PersistedState(
        playlist = listOf(PersistedSongItem(
            id = 11L, name = "Synthetic", artist = "Artist", album = "Album", albumId = 0L,
            durationMs = 10_000L, coverUrl = null, channelId = "netease", audioId = "11"
        )), index = 0, positionMs = 1_500L, repeatMode = 2
    )
}
