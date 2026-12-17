package moe.ouom.neriplayer.core.player.playback

import androidx.media3.common.Player
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.runtime.stats.PlaybackStatsOwner
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackProgressUpdatesTest {
    private val manager = PlayerManager
    private val fake = FakeExoPlayer()
    private val previousMain = manager.mainScope
    private val previousStats = manager.playbackStatsOwner
    private val attempt = manager.playbackAttempt.snapshotForTest()
    private val startup = manager.playbackStartupWatchdog.snapshotForTest()
    private val runtime = manager.playbackRuntimeWatchdog.snapshotForTest()
    private val initialized = manager.initialized
    private val previousPlayer = manager.engine.playerForTest
    private val position = manager.playbackPositionFlow.value
    private val duration = manager.playbackProgressOwner.duration.value
    private val previousSeek = manager.playbackProgressOwner.pendingSeekPositionOrNull()
    private val expedited = manager.playbackProgressOwner.expeditedYouTubeSeekRecoveryPending

    @Before
    fun setUp() {
        PlayerTestEnvironment.install()
        manager.playbackAttempt.overrideForTest { copy(pendingMediaLoadActive = false) }
        manager.playbackAttempt.resetProgressBaseline(0L)
        manager.playbackProgressOwner.clearPendingSeekPosition()
        fake.playbackState = Player.STATE_READY
        fake.playWhenReady = true
        fake.isPlaying = true
        fake.positionMs = 2_000L
        fake.durationMs = 180_000L
    }

    @After
    fun tearDown() {
        manager.progressUpdates.stopProgressUpdatesImpl()
        manager.engine.installForTest(player = previousPlayer, initialized = initialized)
        manager.runtimeSession.installForTest(mainScope = previousMain, playbackStatsOwner = previousStats)
        manager.playbackAttempt.restoreForTest(attempt)
        manager.playbackStartupWatchdog.restoreForTest(startup)
        manager.playbackRuntimeWatchdog.restoreForTest(runtime)
        manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, position)
        manager.playbackProgressOwner.setDuration(duration)
        manager.playbackProgressOwner.clearPendingSeekPosition()
        previousSeek?.let(manager.playbackProgressOwner::rememberPendingSeekPosition)
        manager.playbackProgressOwner.setExpeditedYouTubeSeekRecoveryPending(expedited)
        manager.playbackProgressOwner.resetStatsClock()
        PlayerTestEnvironment.reset()
    }

    @Test
    fun `starting updates during teardown never reads a detached player`() {
        manager.engine.installForTest(player = fake.player, initialized = false)
        manager.progressUpdates.startProgressUpdates()
        verify(fake.player, never()).currentMediaItem
        manager.engine.installForTest(player = null, initialized = false)
        manager.progressUpdates.startProgressUpdates()
        assertFalse(manager.playbackProgressTicker.isRunning())
        manager.engine.installForTest(initialized = true)
        manager.progressUpdates.startProgressUpdates()
        assertFalse(manager.playbackProgressTicker.isRunning())
    }

    @Test
    fun `startup and runtime monitoring share a single actual position sample`() = runTest {
        startUpdates()
        assertTrue(manager.playbackAttempt.progressAdvanceReported)
        assertEquals(2_000L, manager.playbackPositionFlow.value)
        assertEquals(2_000L, manager.playbackRuntimeWatchdog.snapshotForTest().lastProgressPositionMs)
        verify(fake.player).currentPosition
    }

    @Test
    fun `the displayed seek target cannot make a stalled player look healthy`() = runTest {
        fake.positionMs = 0L
        manager.playbackProgressOwner.rememberPendingSeekPosition(45_000L)
        startUpdates()
        assertFalse(manager.playbackAttempt.progressAdvanceReported)
        assertEquals(45_000L, manager.playbackPositionFlow.value)
        verify(fake.player).currentPosition
    }

    @Test
    fun `an active ticker stops on detach without reading the released player again`() = runTest {
        manager.playbackAttempt.markProgressAdvanceReported()
        startUpdates()
        assertTrue(manager.playbackProgressTicker.isRunning())
        manager.engine.installForTest(player = null)
        advanceTimeBy(5_000L)
        runCurrent()
        assertFalse(manager.playbackProgressTicker.isRunning())
        verify(fake.player).currentPosition
    }

    private fun TestScope.startUpdates() {
        manager.runtimeSession.installForTest(mainScope = backgroundScope, playbackStatsOwner = mock(PlaybackStatsOwner::class.java))
        manager.engine.installForTest(player = fake.player, initialized = true)
        manager.progressUpdates.startProgressUpdates()
        runCurrent()
    }
}
