package moe.ouom.neriplayer.core.player.watchdog

import moe.ouom.neriplayer.core.player.STARTUP_STALL_REMOTE_TIMEOUT_MS
import android.os.SystemClock
import androidx.media3.common.Player
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mockStatic

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackBufferingWatchdogTest {
    private val manager = PlayerManager

    @Test
    fun `buffer fluctuations do not count as progress and a seek starts a new baseline`() {
        val refill = PlaybackBufferingProgress()
        fun observe(bufferedMs: Long, generation: Long = 1L) =
            refill.observe(Player.STATE_BUFFERING, bufferedMs, generation)

        assertFalse(observe(1_200L))
        assertFalse(observe(600L))
        assertFalse(observe(1_200L))
        assertTrue(observe(1_300L))
        assertFalse(observe(200L, generation = 2L))
        assertTrue(observe(300L, generation = 2L))
        assertFalse(refill.observe(Player.STATE_READY, 2_000L, generation = 2L))
        assertFalse(observe(50L, generation = 2L))
        assertTrue(observe(100L, generation = 2L))
    }

    @Test
    fun `mid-track rebuffer does not arm a second startup watchdog`() = runTest {
        withBufferingPlayer { fake ->
            fake.positionMs = 135_338L
            manager.playbackAttempt.overrideForTest { copy(progressAdvanceReported = true) }
            manager.playbackStartupWatchdog.schedule("state_buffering")
            assertFalse(manager.playbackStartupWatchdog.isRunning())

            manager.playbackAttempt.resetProgressBaseline(fake.positionMs)
            manager.playbackStartupWatchdog.schedule("refresh_applied")
            assertTrue(manager.playbackStartupWatchdog.isRunning())
        }
    }

    @Test
    fun `slow startup keeps its source until the buffer stops growing`() = runTest {
        withBufferingPlayer { fake ->
            manager.playbackStartupWatchdog.schedule("media_resolved")
            testScheduler.runCurrent()
            repeat(5) {
                testScheduler.advanceTimeBy(3_000L)
                fake.bufferedDurationMs += 450L
                testScheduler.runCurrent()
            }
            assertEquals(0, manager.playbackStartupWatchdog.recoveryAttempts)
            testScheduler.advanceTimeBy(STARTUP_STALL_REMOTE_TIMEOUT_MS + 1L)
            assertTrue(manager.playbackStartupWatchdog.recoveryAttempts > 0)
        }
    }

    @Test
    fun `refill after the early check gets a full hard timeout once it freezes`() = runTest {
        withBufferingPlayer { fake ->
            fake.bufferedDurationMs = 2_100L
            manager.playbackStartupWatchdog.schedule("state_buffering")
            testScheduler.advanceTimeBy(6_000L)
            fake.bufferedDurationMs = 2_500L
            testScheduler.advanceTimeBy(10_499L)
            assertEquals(0, manager.playbackStartupWatchdog.recoveryAttempts)
            testScheduler.advanceTimeBy(2L)
            assertTrue(manager.playbackStartupWatchdog.recoveryAttempts > 0)
        }
    }

    @Test
    fun `runtime recovery waits for refill progress to stop`() = runTest {
        withBufferingPlayer { fake ->
            fake.positionMs = 135_338L
            manager.playbackAttempt.overrideForTest { copy(progressAdvanceReported = true) }
            manager.playbackRuntimeWatchdog.schedule("state_buffering")
            testScheduler.runCurrent()
            repeat(6) {
                testScheduler.advanceTimeBy(3_000L)
                fake.bufferedDurationMs += 450L
                testScheduler.runCurrent()
            }
            assertEquals(0, manager.playbackRuntimeWatchdog.snapshotForTest().recoveryAttempts)
            testScheduler.advanceTimeBy(13_500L)
            testScheduler.runCurrent()
            assertEquals(1, manager.playbackRuntimeWatchdog.snapshotForTest().recoveryAttempts)
        }
    }

    private fun TestScope.withBufferingPlayer(block: (FakeExoPlayer) -> Unit) {
        val previousScope = manager.mainScope
        val previousInitialized = manager.initialized
        val previousResume = manager.resumePlaybackRequested
        val previousSong = manager.currentSongFlow.value
        val previousAttempt = manager.playbackAttempt.snapshotForTest()
        val previousStartupWatchdog = manager.playbackStartupWatchdog.snapshotForTest()
        val previousRuntimeWatchdog = manager.playbackRuntimeWatchdog.snapshotForTest()
        val previousOffload = manager.lastRequiresPcmAudioProcessing
        val previousFallback = manager.audioOffloadStallFallbackActive
        val fake = FakeExoPlayer().apply {
            playbackState = Player.STATE_BUFFERING
            playWhenReady = true
        }
        fake.installInto(manager) {
            mockStatic(SystemClock::class.java).use { clock ->
                clock.`when`<Long> { SystemClock.elapsedRealtime() }.thenAnswer { testScheduler.currentTime + 1L }
                try {
                    manager.playbackStartupWatchdog.overrideForTest { copy(job = null) }
                    manager.playbackRuntimeWatchdog.overrideForTest { copy(job = null) }
                    manager.playbackAttempt.overrideForTest { copy(pendingMediaLoadActive = false) }
                    manager.runtimeSession.installForTest(mainScope = backgroundScope)
                    manager.engine.installForTest(initialized = true)
                    manager.playbackResume.updateResumeRequested(true)
                    manager.nowPlaying.publishCurrentSong(SongItem(
                        id = 425L, name = "FLAC", artist = "Artist", album = "Album",
                        albumId = 42L, durationMs = 180_000L, coverUrl = null
                    ))
                    manager.playbackAttempt.resetProgressBaseline(0L)
                    manager.playbackStartupWatchdog.resetRecoveryAttempts()
                    manager.engine.installForTest(lastRequiresPcmAudioProcessing = false)
                    manager.engine.installForTest(audioOffloadStallFallbackActive = false)
                    manager.playbackRuntimeWatchdog.reset("test_setup")
                    block(fake)
                } finally {
                    manager.playbackStartupWatchdog.cancel("test_teardown")
                    manager.playbackRuntimeWatchdog.reset("test_teardown")
                    manager.runtimeSession.installForTest(mainScope = previousScope)
                    manager.engine.installForTest(initialized = previousInitialized)
                    manager.playbackResume.updateResumeRequested(previousResume)
                    manager.nowPlaying.publishCurrentSong(previousSong)
                    manager.playbackAttempt.overrideForTest {
                        copy(
                            progressAdvanceReported = previousAttempt.progressAdvanceReported,
                            progressBaselinePositionMs = previousAttempt.progressBaselinePositionMs,
                            pendingMediaLoadActive = previousAttempt.pendingMediaLoadActive
                        )
                    }
                    manager.playbackStartupWatchdog.restoreForTest(previousStartupWatchdog)
                    manager.playbackRuntimeWatchdog.restoreForTest(previousRuntimeWatchdog)
                    manager.engine.installForTest(lastRequiresPcmAudioProcessing = previousOffload)
                    manager.engine.installForTest(audioOffloadStallFallbackActive = previousFallback)
                }
            }
        }
    }
}
