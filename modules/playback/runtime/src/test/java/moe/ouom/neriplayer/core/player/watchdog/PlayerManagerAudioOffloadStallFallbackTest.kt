package moe.ouom.neriplayer.core.player.watchdog

import moe.ouom.neriplayer.core.player.STARTUP_STALL_POSITION_TOLERANCE_MS
import moe.ouom.neriplayer.core.player.STARTUP_STALL_REMOTE_TIMEOUT_MS
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerManagerAudioOffloadStallFallbackTest {
    private val manager = PlayerManager
    private val previousInitialized = manager.initialized
    private val previousResumeRequested = manager.resumePlaybackRequested
    private val previousSong = manager.currentSongFlow.value
    private val previousMediaUrl = manager.currentMedia.mediaUrl.value
    private val previousAudioInfo = manager.currentMedia.audioInfo.value
    private val previousRequiresPcm = manager.lastRequiresPcmAudioProcessing
    private val previousFallback = manager.audioOffloadStallFallbackActive
    private val previousAttempts = manager.playbackStartupWatchdog.recoveryAttempts
    private val previousFailures = manager.playbackAttempt.consecutivePlayFailures
    private val previousMainScope = manager.mainScope

    @After
    fun tearDown() {
        manager.playbackStartupWatchdog.cancel("test_teardown")
        manager.engine.installForTest(initialized = previousInitialized)
        manager.playbackResume.updateResumeRequested(previousResumeRequested)
        manager.nowPlaying.publishCurrentSong(previousSong)
        manager.currentMedia.publishMediaUrl(previousMediaUrl)
        manager.currentMedia.publishAudioInfo(previousAudioInfo)
        manager.engine.installForTest(lastRequiresPcmAudioProcessing = previousRequiresPcm)
        manager.engine.installForTest(audioOffloadStallFallbackActive = previousFallback)
        manager.playbackStartupWatchdog.overrideForTest { copy(recoveryAttempts = previousAttempts) }
        manager.playbackAttempt.overrideForTest { copy(consecutivePlayFailures = previousFailures) }
        manager.runtimeSession.installForTest(mainScope = previousMainScope)
    }

    @Test
    fun `offload fallback only triggers once for an offloaded track buffering at the start`() {
        assertTrue(fallback())
        assertTrue(fallback(positionMs = STARTUP_STALL_POSITION_TOLERANCE_MS))
        assertFalse(fallback(offloadEnabled = false))
        assertFalse(fallback(alreadyTried = true))
        assertFalse(fallback(playbackState = Player.STATE_READY))
        assertFalse(fallback(playbackState = Player.STATE_IDLE))
        assertFalse(fallback(positionMs = STARTUP_STALL_POSITION_TOLERANCE_MS + 1L))
    }

    @Test
    fun `startup stall on an offloaded local track switches to pcm and re-prepares in place`() = runTest {
        val fake = FakeExoPlayer().apply {
            playbackState = Player.STATE_BUFFERING
            playWhenReady = true
            positionMs = 0L
            bufferedDurationMs = 30_000L
        }
        manager.runtimeSession.installForTest(mainScope = backgroundScope)
        fake.installInto(manager) {
            manager.engine.installForTest(initialized = true)
            manager.playbackResume.updateResumeRequested(true)
            manager.nowPlaying.publishCurrentSong(downloadedNeteaseSong())
            manager.currentMedia.publishMediaUrl("file:///storage/emulated/0/Music/offload.mp3")
            manager.currentMedia.publishAudioInfo(PlaybackAudioInfo(source = PlaybackAudioSource.LOCAL))
            manager.engine.installForTest(lastRequiresPcmAudioProcessing = false)
            manager.engine.installForTest(audioOffloadStallFallbackActive = false)
            manager.playbackStartupWatchdog.overrideForTest { copy(recoveryAttempts = 0) }
            val failuresBefore = manager.playbackAttempt.consecutivePlayFailures

            manager.playbackStartupWatchdog.schedule(reason = "test")
            testScheduler.advanceTimeBy(STARTUP_STALL_REMOTE_TIMEOUT_MS + 1L)
            testScheduler.runCurrent()

            assertTrue(manager.audioOffloadStallFallbackActive)
            assertEquals(true, manager.lastRequiresPcmAudioProcessing)
            assertEquals(
                AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED,
                fake.trackSelectionParameters.audioOffloadPreferences.audioOffloadMode
            )
            assertEquals(
                listOf("trackSelectionParameters", "stop", "seekTo(0,0)", "prepare", "playWhenReady=true"),
                fake.commands
            )
            assertEquals(failuresBefore, manager.playbackAttempt.consecutivePlayFailures)
        }
    }

    private fun fallback(
        offloadEnabled: Boolean = true,
        playbackState: Int = Player.STATE_BUFFERING,
        positionMs: Long = 0L,
        alreadyTried: Boolean = false
    ): Boolean = shouldTryAudioOffloadStallFallback(offloadEnabled, playbackState, positionMs, alreadyTried)

    private fun downloadedNeteaseSong() = SongItem(
        id = 425L,
        name = "Offload stall",
        artist = "Artist",
        album = "Album",
        albumId = 42L,
        durationMs = 180_000L,
        coverUrl = null
    )
}
