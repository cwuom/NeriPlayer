package moe.ouom.neriplayer.core.player.persistence

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerManagerCurrentSongCommandsTest {
    private val manager = PlayerManager
    private val pausedScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher())
    private val previousQueue = manager.currentQueueSnapshot()
    private val previousIoScope = manager.ioScope
    private val previousPosition = manager.playbackPositionFlow.value
    private val previousSuppressAutoResume = manager.playbackResume.autoResumeSuppressedForSession

    @Before
    fun setUp() {
        PlayerTestEnvironment.install()
        assertFalse(manager.isApplicationInitialized())
        manager.runtimeSession.installForTest(ioScope = pausedScope)
    }

    @After
    fun tearDown() {
        manager.engine.installForTest(initialized = false)
        manager.nowPlaying.publishCurrentSong(null)
        manager.publishCurrentQueue(previousQueue.playlist, previousQueue.currentIndex)
        manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, previousPosition)
        if (previousSuppressAutoResume) {
            manager.playbackResume.suppressAutoResumeForSession()
        } else {
            manager.playbackResume.allowAutoResumeForSession()
        }
        manager.runtimeSession.installForTest(ioScope = previousIoScope)
        pausedScope.cancel()
        PlayerTestEnvironment.reset()
    }

    @Test
    fun `current song commands are ignored before initialization or without a current song`() {
        runCurrentSongCommands()
        assertEquals(0, launchedJobs())

        manager.engine.installForTest(initialized = true)
        runCurrentSongCommands()
        assertEquals(0, launchedJobs())
    }

    @Test
    fun `current song commands queue their repository work`() {
        manager.engine.installForTest(initialized = true)
        manager.nowPlaying.publishCurrentSong(song)

        runCurrentSongCommands()

        assertEquals(4, launchedJobs())
    }

    @Test
    fun `setting a favorite by song does not depend on the current song`() {
        manager.currentSongFavorites.setFavorite(song, favorite = true)
        assertEquals(0, launchedJobs())

        manager.engine.installForTest(initialized = true)
        manager.currentSongFavorites.setFavorite(song, favorite = true)
        manager.currentSongFavorites.setFavorite(song, favorite = false)

        assertEquals(2, launchedJobs())
    }

    @Test
    fun `bili audio playback is ignored before initialization and with an empty selection`() {
        // 未初始化时点击只记日志，不能在主线程抛异常
        manager.playBiliVideoAsAudio(emptyList(), startIndex = 0)
        assertEquals(0, launchedJobs())

        manager.engine.installForTest(initialized = true)
        manager.playBiliVideoAsAudio(emptyList(), startIndex = 0)

        assertEquals(0, launchedJobs())
    }

    @Test
    fun `auto resume suppression needs an initialized non empty queue`() {
        manager.publishCurrentQueue(listOf(song), 0)
        manager.statePersistence.suppressFutureAutoResumeForCurrentSessionImpl()
        assertFalse(manager.playbackResume.autoResumeSuppressedForSession)

        manager.engine.installForTest(initialized = true)
        manager.publishCurrentQueue(emptyList(), -1)
        manager.statePersistence.suppressFutureAutoResumeForCurrentSessionImpl()
        assertFalse(manager.playbackResume.autoResumeSuppressedForSession)
    }

    @Test
    fun `auto resume suppression keeps the last known position without a player`() {
        manager.engine.installForTest(initialized = true)
        manager.publishCurrentQueue(listOf(song), 0)
        manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, -5L)

        manager.statePersistence.suppressFutureAutoResumeForCurrentSessionImpl()

        assertTrue(manager.playbackResume.autoResumeSuppressedForSession)
        assertEquals(0L, manager.playbackPositionFlow.value)
    }

    @Test
    fun `auto resume suppression captures the player position`() {
        val fake = FakeExoPlayer().apply { positionMs = 42_000L }
        fake.installInto(manager) {
            manager.engine.installForTest(initialized = true)
            manager.publishCurrentQueue(listOf(song), 0)

            manager.statePersistence.suppressFutureAutoResumeForCurrentSessionImpl(forcePersist = true)

            assertTrue(manager.playbackResume.autoResumeSuppressedForSession)
            assertEquals(42_000L, manager.playbackPositionFlow.value)
        }
    }

    private fun runCurrentSongCommands() {
        manager.currentSongFavorites.addCurrentToFavorites()
        manager.currentSongFavorites.removeCurrentFromFavorites()
        manager.currentSongFavorites.toggleCurrentFavorite()
        manager.currentSongFavorites.addCurrentToPlaylist(playlistId = 7L)
    }

    private fun launchedJobs(): Int = requireNotNull(pausedScope.coroutineContext[Job]).children.count()

    private val song = SongItem(
        id = 7_200_001L,
        name = "Current",
        artist = "Artist",
        album = "Album",
        albumId = 0L,
        durationMs = 180_000L,
        coverUrl = null
    )
}
