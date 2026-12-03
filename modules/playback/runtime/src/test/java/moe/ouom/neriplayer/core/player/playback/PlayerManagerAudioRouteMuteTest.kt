package moe.ouom.neriplayer.core.player.playback

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerManagerAudioRouteMuteTest {
    private val manager = PlayerManager
    private val previousMainScope = manager.mainScope
    private val fake = FakeExoPlayer()

    @Before
    fun setUp() {
        PlayerTestEnvironment.install()
    }

    @After
    fun tearDown() {
        manager.playbackVolume.overrideAudioRouteMuteForTest(restoreVolume = null)
        manager.playbackVolume.overrideAudioRouteMuteForTest(requiresExplicitRestore = false)
        manager.playbackVolume.overrideAudioRouteMuteForTest(suppressed = false)
        manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, false)
        manager.playbackProgressTicker.restoreForTest(null)
        manager.playbackVolume.volumeFadeJobForTest?.cancel()
        manager.playbackVolume.volumeFadeJobForTest = null
        manager.playbackAttempt.overrideForTest { copy(pendingMediaLoadActive = false) }
        manager.runtimeSession.installForTest(mainScope = previousMainScope)
        PlayerTestEnvironment.reset()
    }

    @Test
    fun `route loss mutes the player and an explicit restore brings the captured volume back`() = runTest {
        manager.runtimeSession.installForTest(mainScope = backgroundScope)
        fake.volume = 0.8f
        fake.installInto(manager) {
            manager.playbackVolume.suppressPlaybackForAudioRouteLoss("unplugged")
            fake.volume = 0.3f
            manager.playbackVolume.suppressPlaybackForAudioRouteLoss("unplugged_again")

            assertEquals(0f, fake.volume, 0f)
            assertTrue(manager.audioRouteMuteSuppressedFlow.value)

            manager.playbackVolume.restoreAudioRouteMute()

            assertEquals(0.8f, fake.volume, 0f)
            assertFalse(manager.audioRouteMuteSuppressedFlow.value)
            assertNull(manager.playbackVolume.audioRouteMuteRestoreVolume)
        }
    }

    @Test
    fun `route loss on a silent player does not enter the muted state`() = runTest {
        manager.runtimeSession.installForTest(mainScope = backgroundScope)
        fake.volume = 0f
        fake.installInto(manager) {
            manager.playbackVolume.suppressPlaybackForAudioRouteLoss("unplugged")

            assertFalse(manager.audioRouteMuteSuppressedFlow.value)
            assertNull(manager.playbackVolume.audioRouteMuteRestoreVolume)
        }
    }

    @Test
    fun `route loss before the first fade step preserves an audible restore target`() = runTest {
        manager.runtimeSession.installForTest(mainScope = backgroundScope)
        fake.volume = 0f
        fake.playWhenReady = true
        val fade = Job()
        manager.playbackVolume.volumeFadeJobForTest = fade
        fake.installInto(manager) {
            manager.playbackVolume.suppressPlaybackForAudioRouteLoss("fade_start")

            assertTrue(fade.isCancelled)
            assertTrue(manager.audioRouteMuteSuppressedFlow.value)
            assertEquals(0f, fake.volume, 0f)
            manager.playbackVolume.restorePlaybackAfterTransientAudioRouteLoss("route_back")
            assertEquals(1f, fake.volume, 0f)
        }
    }

    @Test
    fun `route loss during fade restores the target instead of a partial step`() = runTest {
        manager.runtimeSession.installForTest(mainScope = backgroundScope)
        fake.volume = 0.05f
        fake.playWhenReady = true
        manager.playbackVolume.volumeFadeJobForTest = Job()
        fake.installInto(manager) {
            manager.playbackVolume.suppressPlaybackForAudioRouteLoss("fade_in_progress")
            manager.playbackVolume.restorePlaybackAfterTransientAudioRouteLoss("route_back")
            assertEquals(1f, fake.volume, 0f)
        }
    }

    @Test
    fun `route loss while preparing a silent track retains suppression until restoration`() = runTest {
        manager.runtimeSession.installForTest(mainScope = backgroundScope)
        manager.playbackAttempt.overrideForTest { copy(pendingMediaLoadActive = true) }
        fake.volume = 0f
        fake.installInto(manager) {
            manager.playbackVolume.suppressPlaybackForAudioRouteLoss("preparing")
            assertTrue(manager.audioRouteMuteSuppressedFlow.value)
            manager.playbackVolume.restoreAudioRouteMute()
            assertEquals(1f, fake.volume, 0f)
        }
    }

    @Test
    fun `route loss stays muted while a pending fade out completes`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        manager.runtimeSession.installForTest(mainScope = backgroundScope)
        manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, true)
        try {
            fake.installInto(manager) {
                val fade = launch {
                    manager.playbackVolume.fadeOutCurrentPlaybackIfNeeded(enabled = true, fadeOutDurationMs = 200L)
                }
                runCurrent()
                manager.playbackVolume.suppressPlaybackForAudioRouteLoss("fade_out")
                advanceTimeBy(100L)
                runCurrent()
                assertEquals(0f, fake.volume, 0f)
                fade.cancel()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `restore without a captured volume only clears the muted flags`() = runTest {
        manager.runtimeSession.installForTest(mainScope = backgroundScope)
        manager.playbackVolume.overrideAudioRouteMuteForTest(requiresExplicitRestore = true)
        manager.playbackVolume.overrideAudioRouteMuteForTest(suppressed = true)
        fake.volume = 0.4f
        fake.installInto(manager) {
            manager.playbackVolume.restoreAudioRouteMute()

            assertEquals(0.4f, fake.volume, 0f)
        }
        assertFalse(manager.playbackVolume.audioRouteMuteRequiresExplicitRestore)
        assertFalse(manager.audioRouteMuteSuppressedFlow.value)
    }

    @Test
    fun `transient route recovery restores volume only for active playback`() = runTest {
        manager.runtimeSession.installForTest(mainScope = backgroundScope)
        fake.installInto(manager) {
            fake.volume = 0f
            manager.playbackVolume.overrideAudioRouteMuteForTest(restoreVolume = 0.6f)
            manager.playbackVolume.overrideAudioRouteMuteForTest(suppressed = true)
            manager.playbackVolume.restorePlaybackAfterTransientAudioRouteLoss("route_back_idle")
            assertEquals(0f, fake.volume, 0f)
            assertFalse(manager.audioRouteMuteSuppressedFlow.value)

            fake.playWhenReady = true
            manager.playbackVolume.overrideAudioRouteMuteForTest(restoreVolume = 0.6f)
            manager.playbackVolume.restorePlaybackAfterTransientAudioRouteLoss("route_back_playing")
            assertEquals(0.6f, fake.volume, 0f)
            assertNull(manager.playbackVolume.audioRouteMuteRestoreVolume)
        }
    }

    @Test
    fun `stopping progress updates cancels the running progress job`() = runTest {
        manager.runtimeSession.installForTest(mainScope = backgroundScope)
        val running = Job()
        manager.playbackProgressTicker.restoreForTest(running)
        manager.stopProgressUpdatesImpl()
        assertTrue(running.isCancelled)
        assertNull(manager.playbackProgressTicker.jobForTest())

        manager.playbackProgressTicker.restoreForTest(Job().apply { complete() })
        manager.stopProgressUpdatesImpl()
        assertNull(manager.playbackProgressTicker.jobForTest())

        manager.stopProgressUpdatesImpl()
        assertNull(manager.playbackProgressTicker.jobForTest())
    }

    @Test
    fun `transient recovery keeps an explicit listener mute and ignores a missing capture`() = runTest {
        manager.runtimeSession.installForTest(mainScope = backgroundScope)
        fake.installInto(manager) {
            fake.volume = 0f
            fake.playWhenReady = true
            manager.playbackVolume.overrideAudioRouteMuteForTest(restoreVolume = 0.5f)
            manager.playbackVolume.overrideAudioRouteMuteForTest(requiresExplicitRestore = true)
            manager.playbackVolume.restorePlaybackAfterTransientAudioRouteLoss("listener")
            assertEquals(0f, fake.volume, 0f)
            assertEquals(0.5f, manager.playbackVolume.audioRouteMuteRestoreVolume)

            manager.playbackVolume.overrideAudioRouteMuteForTest(requiresExplicitRestore = false)
            manager.playbackVolume.overrideAudioRouteMuteForTest(restoreVolume = null)
            manager.playbackVolume.overrideAudioRouteMuteForTest(suppressed = true)
            manager.playbackVolume.restorePlaybackAfterTransientAudioRouteLoss("nothing_captured")
            assertFalse(manager.audioRouteMuteSuppressedFlow.value)
            assertEquals(0f, fake.volume, 0f)
        }
    }
}
