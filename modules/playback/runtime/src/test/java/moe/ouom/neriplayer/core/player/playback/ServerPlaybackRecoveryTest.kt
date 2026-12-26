package moe.ouom.neriplayer.core.player.playback

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter

@OptIn(ExperimentalCoroutinesApi::class)
class ServerPlaybackRecoveryTest {
    private val manager = PlayerManager
    private val previousQueue = manager.currentQueueSnapshot()
    private val previousSong = manager.currentSongFlow.value
    private val previousPosition = manager.playbackPositionFlow.value
    private val previousToken = manager.playbackRequestToken
    private val previousRecovery = manager.urlRefresh.serverRecoveryPosition
    private val previousRestoredPosition = manager.playbackResume.restoredResumePositionMs
    private val previousRestoredResume = manager.playbackResume.restoredShouldResume
    private val previousRememberProgress = manager.playerPreferences.behavior.keepLastPlaybackProgressEnabled
    private val previousPendingSeek = manager.pendingSeekPositionOrNull()
    private val previousPendingLoad = manager.playbackAttempt.pendingMediaLoadActive
    private val previousInitialized = manager.initialized
    private val previousMainScope = manager.mainScope
    private val previousIoScope = manager.ioScope
    private val ref = ServerSongRef("00000000-0000-0000-0000-000000000001", "song-1")
    private val song = SongItem(
        1L, "Server song", "Artist", "Album", 0L, 180_000L, null,
        channelId = ServerSongRef.CHANNEL, audioId = ref.audioId, mediaUri = ref.mediaUri
    )

    @Before
    fun setUp() {
        PlayerTestEnvironment.install()
        manager.publishCurrentQueue(listOf(song), 0)
        manager.nowPlaying.publishCurrentSong(song)
        manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, 30_000L)
        manager.playbackAttempt.overrideForTest { copy(requestToken = 10L) }
        manager.urlRefresh.clearServerRecoveryPosition()
        manager.playerPreferences.updateBehavior { current -> current.copy(keepLastPlaybackProgressEnabled = false) }
        manager.playbackAttempt.overrideForTest { copy(pendingMediaLoadActive = true) }
        manager.clearPendingSeekPosition()
    }

    @After
    fun tearDown() {
        manager.publishCurrentQueue(previousQueue.playlist, previousQueue.currentIndex)
        manager.nowPlaying.publishCurrentSong(previousSong)
        manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, previousPosition)
        manager.playbackAttempt.overrideForTest { copy(requestToken = previousToken) }
        manager.urlRefresh.clearServerRecoveryPosition()
        previousRecovery?.let { (songKey, positionMs) ->
            manager.urlRefresh.rememberServerRecoveryPosition(songKey, positionMs)
        }
        manager.playbackResume.setRestored(previousRestoredPosition, previousRestoredResume)
        manager.playerPreferences.updateBehavior { current -> current.copy(keepLastPlaybackProgressEnabled = previousRememberProgress) }
        manager.clearPendingSeekPosition()
        previousPendingSeek?.let(manager::rememberPendingSeekPosition)
        manager.playbackAttempt.overrideForTest { copy(pendingMediaLoadActive = previousPendingLoad) }
        manager.engine.installForTest(initialized = previousInitialized)
        manager.runtimeSession.installForTest(mainScope = previousMainScope)
        manager.runtimeSession.installForTest(ioScope = previousIoScope)
        Dispatchers.resetMain()
        PlayerTestEnvironment.reset()
    }

    @Test
    fun `URL failure preserves a seek made while the request was pending`() = preservesPosition(75_000L)

    @Test
    fun `URL failure preserves an explicit seek to zero`() = preservesPosition(0L)

    @Test
    fun `URL failure without a seek preserves the original resume position`() = preservesPosition(null)

    @Test
    fun `a seek made before the retry replaces the remembered position`() {
        val key = AppQueueSongIdentity.stableKey(song)
        FakeExoPlayer().installInto(manager) {
            runTest {
                Dispatchers.setMain(StandardTestDispatcher(testScheduler))
                manager.runtimeSession.installForTest(mainScope = backgroundScope, ioScope = backgroundScope)
                manager.engine.installForTest(initialized = true)
                manager.seekTo(90_000L)
                assertNull("an ordinary seek remembers nothing", manager.urlRefresh.serverRecoveryPosition)

                manager.urlRefresh.rememberServerRecoveryPosition(key, 42_000L)
                for (positionMs in listOf(90_000L, 0L)) {
                    manager.seekTo(positionMs)
                    assertEquals(positionMs, manager.serverRecovery.resolveManualResumeWithServerRecovery(song, false).resumePositionMs)
                }

                manager.urlRefresh.rememberServerRecoveryPosition("another song", 42_000L)
                manager.seekTo(90_000L)
                assertEquals("another song" to 42_000L, manager.urlRefresh.serverRecoveryPosition)
            }
        }
    }

    @Test
    fun `server recovery port stops playback without removing the queue`() {
        FakeExoPlayer().installInto(manager) {
            runTest {
                Dispatchers.setMain(StandardTestDispatcher(testScheduler))
                manager.runtimeSession.installForTest(mainScope = backgroundScope, ioScope = backgroundScope)
                PlayerManagerServerPlaybackRecoveryPort.stopPlaybackPreservingQueue(clearMediaUrl = true)

                assertEquals(listOf(song), manager.currentQueueSnapshot().playlist)
                assertFalse(manager.resumePlaybackRequested)
                assertNull(manager.currentMediaUrlFlow.value)
            }
        }
    }

    private fun preservesPosition(pendingSeek: Long?) {
        FakeExoPlayer().installInto(manager) {
            runTest {
                Dispatchers.setMain(StandardTestDispatcher(testScheduler))
                manager.runtimeSession.installForTest(mainScope = backgroundScope, ioScope = backgroundScope)
                pendingSeek?.let(manager::rememberPendingSeekPosition)

                assertTrue(manager.serverRecovery.preserveServerPlaybackForRetry(song, 30_000L, 10L))

                val expected = pendingSeek ?: 30_000L
                assertEquals(expected, manager.playbackPositionFlow.value)
                assertEquals(expected, manager.playbackResume.restoredResumePositionMs)
                assertFalse(manager.playbackResume.restoredShouldResume)
                assertEquals(AppQueueSongIdentity.stableKey(song) to expected, manager.urlRefresh.serverRecoveryPosition)
                assertEquals(expected, manager.serverRecovery.resolveManualResumeWithServerRecovery(song, false).resumePositionMs)
                assertEquals(song, manager.currentSongFlow.value)
                assertEquals(listOf(song), manager.currentQueueSnapshot().playlist)
                assertNull(manager.pendingSeekPositionOrNull())
                assertFalse(manager.playerPreferences.behavior.keepLastPlaybackProgressEnabled)
            }
        }
    }

    @Test
    fun `a stale failure does not consume the newer request's seek or recovery position`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        manager.rememberPendingSeekPosition(75_000L)
        val recovery = AppQueueSongIdentity.stableKey(song) to 60_000L
        manager.urlRefresh.rememberServerRecoveryPosition(recovery.first, recovery.second)

        assertTrue(manager.serverRecovery.preserveServerPlaybackForRetry(song, 30_000L, 9L))

        assertEquals(10L, manager.playbackRequestToken)
        assertEquals(30_000L, manager.playbackPositionFlow.value)
        assertEquals(75_000L, manager.pendingSeekPositionOrNull())
        assertEquals(recovery, manager.urlRefresh.serverRecoveryPosition)
    }

    @Test
    fun `ordinary sources keep their existing URL failure path`() = runTest {
        val ordinarySong = song.copy(channelId = null, audioId = null, mediaUri = null)
        assertFalse(manager.serverRecovery.preserveServerPlaybackForRetry(ordinarySong, 30_000L, 10L))
        assertNull(manager.urlRefresh.serverRecoveryPosition)
        assertEquals(10L, manager.playbackRequestToken)
    }

    @Test
    fun `release clears session recovery even when the player is already released`() {
        manager.urlRefresh.rememberServerRecoveryPosition(AppQueueSongIdentity.stableKey(song), 60_000L)
        manager.engine.installForTest(initialized = false)
        assertEquals(60_000L, manager.serverRecovery.resolveManualResumeWithServerRecovery(song, false).resumePositionMs)

        manager.release()

        assertNull(manager.urlRefresh.serverRecoveryPosition)
        assertEquals(0L, manager.serverRecovery.resolveManualResumeWithServerRecovery(song, false).resumePositionMs)
    }
}
