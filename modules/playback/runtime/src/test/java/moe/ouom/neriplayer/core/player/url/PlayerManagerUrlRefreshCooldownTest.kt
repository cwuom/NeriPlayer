package moe.ouom.neriplayer.core.player.url

import android.app.Application
import android.os.SystemClock
import androidx.media3.common.PlaybackException
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.wake.PlaybackTransitionWakeLock
import moe.ouom.neriplayer.core.player.runtime.stats.PlaybackStatsOwner
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class PlayerManagerUrlRefreshCooldownTest {
    private val manager = PlayerManager
    private val badHttpStatus = PlaybackException(
        "CDN rejected the stream", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
    )

    @Test
    fun `bilibili http failures can refresh once per playback request`() = runTest {
        withPlaybackState {
            val biliSong = song(518L).copy(album = "${PlayerManager.BILI_SOURCE_TAG}|BV1Test")
            manager.currentMedia.publishAudioInfo(null)

            assertTrue(manager.tryBeginUrlRefreshAfterPlaybackError(badHttpStatus, biliSong, isOfflineCache = false))
            assertFalse(manager.tryBeginUrlRefreshAfterPlaybackError(badHttpStatus, biliSong, isOfflineCache = false))

            manager.playbackRequestToken++

            assertTrue(manager.tryBeginUrlRefreshAfterPlaybackError(badHttpStatus, biliSong, isOfflineCache = false))
        }
    }

    @Test
    fun `bilibili http refresh limit follows the resolved audio source`() = runTest {
        withPlaybackState {
            val neteaseSong = song(518L)
            manager.currentMedia.publishAudioInfo(PlaybackAudioInfo(PlaybackAudioSource.BILIBILI))

            assertTrue(manager.tryBeginUrlRefreshAfterPlaybackError(badHttpStatus, neteaseSong, isOfflineCache = false))
            assertFalse(manager.tryBeginUrlRefreshAfterPlaybackError(badHttpStatus, neteaseSong, isOfflineCache = false))
            assertTrue(manager.tryBeginUrlRefreshAfterPlaybackError(badHttpStatus, neteaseSong, isOfflineCache = true))

            manager.currentMedia.publishAudioInfo(PlaybackAudioInfo(PlaybackAudioSource.NETEASE))

            assertTrue(manager.tryBeginUrlRefreshAfterPlaybackError(badHttpStatus, neteaseSong, isOfflineCache = false))
        }
    }

    @Test
    fun `cooldown fallback ignores a replaced playback request for the same song`() = runTest {
        withPlaybackState {
            requestCooldownFallback()
            manager.playbackRequestToken++

            runCurrent()

            assertTrue(commands.isEmpty())
            assertEquals(40_000L, positionMs)
        }
    }

    @Test
    fun `cooldown fallback ignores a different current song`() = runTest {
        withPlaybackState {
            requestCooldownFallback()
            manager.nowPlaying.publishCurrentSong(song(519L))

            runCurrent()

            assertTrue(commands.isEmpty())
        }
    }

    @Test
    fun `cooldown fallback does not overwrite a newer seek on the same song`() = runTest {
        withPlaybackState {
            requestCooldownFallback()
            manager.playbackPositionGeneration++
            positionMs = 90_000L
            manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, 90_000L)

            runCurrent()

            assertTrue(commands.isEmpty())
            assertEquals(90_000L, manager.playbackPositionFlow.value)
        }
    }

    @Test
    fun `cooldown fallback does not resume after the user pauses`() = runTest {
        withPlaybackState {
            manager.playbackResume.updateResumeRequested(true)
            requestCooldownFallback(resume = true)
            manager.playbackResume.updateResumeRequested(false)

            runCurrent()

            assertFalse(playWhenReady)
            assertTrue(commands.isEmpty())
        }
    }

    @Test
    fun `cooldown paused fallback does not pause a newer play request`() = runTest {
        withPlaybackState {
            requestCooldownFallback()
            manager.playbackResume.updateResumeRequested(true)
            playWhenReady = true

            runCurrent()

            assertTrue(playWhenReady)
            assertTrue(commands.isEmpty())
        }
    }

    @Test
    fun `current cooldown fallback keeps the requested seek and paused state`() = runTest {
        withPlaybackState {
            requestCooldownFallback()

            runCurrent()

            assertEquals(listOf("seekTo(12000)", "playWhenReady=false", "pause"), commands)
            assertEquals(12_000L, manager.playbackPositionFlow.value)
            assertFalse(playWhenReady)
        }
    }

    @Test
    fun `cooldown failure cannot stop a newer playback request`() = runTest {
        withPlaybackState {
            manager.consecutivePlayFailures = manager.MAX_CONSECUTIVE_FAILURES - 1
            requestCooldownFailure()
            manager.playbackRequestToken++

            runCurrent()

            assertTrue(commands.isEmpty())
            assertEquals(manager.MAX_CONSECUTIVE_FAILURES - 1, manager.consecutivePlayFailures)
        }
    }

    @Test
    fun `cooldown failure cannot advance after a newer seek`() = runTest {
        withPlaybackState {
            requestCooldownFailure()
            manager.playbackPositionGeneration++
            positionMs = 90_000L
            manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, 90_000L)

            runCurrent()

            assertTrue(commands.isEmpty())
            assertEquals(0, manager.consecutivePlayFailures)
            assertEquals(90_000L, manager.playbackPositionFlow.value)
        }
    }

    @Test
    fun `cooldown failure while paused clears pending work without advancing a playable queue`() = runTest {
        for ((resumeRequested, resumeAfterRefresh) in listOf(false to false, false to true, true to false)) {
            assertPausedFailureRetainsQueue(resumeRequested, resumeAfterRefresh)
        }
    }

    private fun TestScope.assertPausedFailureRetainsQueue(resumeRequested: Boolean, resumeAfterRefresh: Boolean) {
        withPlaybackState {
            val pendingIo = CoroutineScope(StandardTestDispatcher(TestCoroutineScheduler()) + SupervisorJob())
            val previousStatsOwner = manager.playbackStatsOwner
            manager.runtimeSession.installForTest(
                playbackStatsOwner = mock(PlaybackStatsOwner::class.java),
                ioScope = pendingIo
            )
            manager.engine.installForTest(initialized = true)
            val queue = listOf(song(518L), song(519L))
            manager.publishCurrentQueue(queue, 0)
            manager.nowPlaying.publishCurrentSong(queue.first())
            manager.playbackResume.updateResumeRequested(resumeRequested)
            manager.pendingMediaLoadActive = true
            manager.rememberPendingSeekPosition(12_000L)
            try {
                manager.refreshCurrentSongUrlImpl(
                    resumePositionMs = 12_000L,
                    allowFallback = false,
                    reason = "paused_seek_failed",
                    resumePlaybackAfterRefresh = resumeAfterRefresh
                )

                runCurrent()

                assertEquals(queue, manager.currentPlaylist)
                assertEquals(0, manager.currentIndex)
                assertEquals(queue.first(), manager.currentSongFlow.value)
                assertFalse(manager.resumePlaybackRequested)
                assertFalse(playWhenReady)
                assertFalse(manager.pendingMediaLoadActive)
                assertEquals(null, manager.pendingSeekPositionOrNull())
            } finally {
                pendingIo.cancel()
                manager.playJob?.cancel()
                PlaybackTransitionWakeLock.release(manager.playbackRequestToken, "cooldown_test")
                manager.runtimeSession.installForTest(playbackStatsOwner = previousStatsOwner)
            }
        }
    }

    private fun requestCooldownFallback(resume: Boolean = false) {
        manager.refreshCurrentSongUrlImpl(
            resumePositionMs = 12_000L,
            allowFallback = true,
            reason = "cooldown_test",
            fallbackSeekPositionMs = 12_000L,
            resumePlaybackAfterRefresh = resume
        )
    }

    private fun requestCooldownFailure() {
        manager.refreshCurrentSongUrlImpl(
            resumePositionMs = 12_000L,
            allowFallback = false,
            reason = "cooldown_test"
        )
    }

    private fun TestScope.withPlaybackState(check: FakeExoPlayer.() -> Unit) {
        val previousMainScope = manager.mainScope
        val previousIoScope = manager.ioScope
        val previousSong = manager.currentSongFlow.value
        val previousPosition = manager.playbackPositionFlow.value
        val previousRequestToken = manager.playbackRequestToken
        val previousPositionGeneration = manager.playbackPositionGeneration
        val previousResumeRequested = manager.resumePlaybackRequested
        val previousRefreshKey = manager.urlRefresh.lastRefreshKey
        val previousRefreshAt = manager.urlRefresh.lastRefreshAtMs
        val previousBiliHttpErrorRefreshRequestToken = manager.urlRefresh.biliHttpErrorRefreshRequestToken
        val previousFailures = manager.consecutivePlayFailures
        val previousMediaUrl = manager.currentMedia.mediaUrl.value
        val previousAudioInfo = manager.currentMedia.audioInfo.value
        val previousIndex = manager.currentIndex
        val previousQueue = manager.currentPlaylist
        val previousInitialized = manager.initialized
        val previousPlayJob = manager.playJob
        val previousPendingSeek = manager.pendingSeekPositionOrNull()
        val previousDuration = manager.playbackDurationFlow.value
        val previousProgressJob = manager.progressJob
        val previousStartupJob = manager.playbackStartupWatchdogJob
        val previousStartupToken = manager.playbackStartupWatchdogToken
        val previousRuntimeJob = manager.playbackRuntimeWatchdogJob
        val previousRuntimeToken = manager.playbackRuntimeWatchdogToken
        val previousRuntimeAttempts = manager.playbackRuntimeStallRecoveryAttempts
        val previousRuntimePosition = manager.playbackRuntimeLastProgressPositionMs
        val previousRuntimeProgressAt = manager.playbackRuntimeLastProgressAtElapsedRealtimeMs
        val previousCandidates = manager.activePlaybackCandidates
        val previousCandidateIndex = manager.activePlaybackUrlIndex
        val previousCandidatePosition = manager.activePlaybackResumePositionMs
        val previousCommandSource = manager.activePlaybackCommandSource
        val previousStartupAttempts = manager.startupStallRecoveryAttempts
        val previousProgressBaseline = manager.playbackProgressBaselinePositionMs
        val previousProgressReported = manager.playbackProgressAdvanceReported
        val previousTrackEnd = manager.lastHandledTrackEndKey
        val previousIsPlaying = manager.isPlayingFlow.value
        val previousPlayWhenReady = manager.playWhenReadyFlow.value
        val previousPlaybackState = manager.playerPlaybackStateFlow.value
        val previousPendingMediaLoad = manager.pendingMediaLoadActive
        val previousMuteVolume = manager.playbackVolume.audioRouteMuteRestoreVolume
        val previousExplicitMute = manager.playbackVolume.audioRouteMuteRequiresExplicitRestore
        val previousMuted = manager.audioRouteMuteSuppressedFlow.value
        val fake = FakeExoPlayer().apply { positionMs = 40_000L }
        PlayerTestEnvironment.install()
        fake.installInto(manager, ApplicationProvider.getApplicationContext<Application>()) {
            try {
                manager.runtimeSession.installForTest(mainScope = backgroundScope, ioScope = backgroundScope)
                manager.progressJob = null
                manager.playbackStartupWatchdogJob = null
                manager.playbackRuntimeWatchdogJob = null
                manager.nowPlaying.publishCurrentSong(song(518L))
                manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, 40_000L)
                manager.playbackRequestToken = 10L
                manager.playbackPositionGeneration = 20L
                manager.playbackResume.updateResumeRequested(false)
                manager.consecutivePlayFailures = 0
                manager.urlRefresh.markRefreshStarted(
                    manager.computeCacheKey(requireNotNull(manager.currentSongFlow.value)),
                    SystemClock.elapsedRealtime()
                )
                manager.urlRefresh.resetBiliHttpErrorRefresh()
                fake.check()
            } finally {
                backgroundScope.coroutineContext.cancelChildren()
                manager.runtimeSession.installForTest(mainScope = previousMainScope, ioScope = previousIoScope)
                manager.nowPlaying.publishCurrentSong(previousSong)
                manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, previousPosition)
                manager.playbackRequestToken = previousRequestToken
                manager.playbackPositionGeneration = previousPositionGeneration
                manager.playbackResume.updateResumeRequested(previousResumeRequested)
                manager.urlRefresh.restoreCooldownForTest(previousRefreshKey, previousRefreshAt)
                manager.urlRefresh.resetBiliHttpErrorRefresh()
                previousBiliHttpErrorRefreshRequestToken?.let(manager.urlRefresh::tryClaimBiliHttpErrorRefresh)
                manager.consecutivePlayFailures = previousFailures
                manager.currentMedia.publishMediaUrl(previousMediaUrl)
                manager.currentMedia.publishAudioInfo(previousAudioInfo)
                manager.selectQueueIndex(previousIndex)
                manager.publishCurrentQueue(previousQueue, previousIndex)
                manager.engine.installForTest(initialized = previousInitialized)
                manager.playJob = previousPlayJob
                manager.clearPendingSeekPosition()
                previousPendingSeek?.let(manager::rememberPendingSeekPosition)
                manager.playbackProgressOwner.setDuration(previousDuration)
                manager.progressJob = previousProgressJob
                manager.playbackStartupWatchdogJob = previousStartupJob
                manager.playbackStartupWatchdogToken = previousStartupToken
                manager.playbackRuntimeWatchdogJob = previousRuntimeJob
                manager.playbackRuntimeWatchdogToken = previousRuntimeToken
                manager.playbackRuntimeStallRecoveryAttempts = previousRuntimeAttempts
                manager.playbackRuntimeLastProgressPositionMs = previousRuntimePosition
                manager.playbackRuntimeLastProgressAtElapsedRealtimeMs = previousRuntimeProgressAt
                manager.activePlaybackCandidates = previousCandidates
                manager.activePlaybackUrlIndex = previousCandidateIndex
                manager.activePlaybackResumePositionMs = previousCandidatePosition
                manager.activePlaybackCommandSource = previousCommandSource
                manager.startupStallRecoveryAttempts = previousStartupAttempts
                manager.playbackProgressBaselinePositionMs = previousProgressBaseline
                manager.playbackProgressAdvanceReported = previousProgressReported
                manager.lastHandledTrackEndKey = previousTrackEnd
                manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, previousIsPlaying)
                manager.nowPlaying.publishPlayWhenReady(previousPlayWhenReady)
                manager.nowPlaying.publishPlayerPlaybackState(previousPlaybackState)
                manager.pendingMediaLoadActive = previousPendingMediaLoad
                manager.playbackVolume.overrideAudioRouteMuteForTest(restoreVolume = previousMuteVolume)
                manager.playbackVolume.overrideAudioRouteMuteForTest(requiresExplicitRestore = previousExplicitMute)
                manager.playbackVolume.overrideAudioRouteMuteForTest(suppressed = previousMuted)
                PlayerTestEnvironment.reset()
            }
        }
    }

    private fun song(id: Long) = SongItem(
        id = id,
        name = "Cooldown $id",
        artist = "Test artist",
        album = "Test album",
        albumId = 0L,
        durationMs = 120_000L,
        coverUrl = null
    )
}
