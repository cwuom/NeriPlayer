package moe.ouom.neriplayer.core.player.url

import moe.ouom.neriplayer.core.player.MAX_CONSECUTIVE_FAILURES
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
import moe.ouom.neriplayer.data.model.extension.ModSongRef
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

            assertTrue(manager.urlRefresher.tryBeginUrlRefreshAfterPlaybackError(badHttpStatus, biliSong, isOfflineCache = false))
            assertFalse(manager.urlRefresher.tryBeginUrlRefreshAfterPlaybackError(badHttpStatus, biliSong, isOfflineCache = false))

            manager.playbackAttempt.advanceRequestToken()

            assertTrue(manager.urlRefresher.tryBeginUrlRefreshAfterPlaybackError(badHttpStatus, biliSong, isOfflineCache = false))
        }
    }

    @Test
    fun `a mod that keeps giving the same broken address is asked only once more`() = runTest {
        withPlaybackState {
            val ref = ModSongRef("a.b", "1")
            val modSong = song(518L).copy(id = ref.numericId, mediaUri = ref.mediaUri, channelId = "mod", audioId = ref.audioId)
            manager.currentMedia.publishAudioInfo(PlaybackAudioInfo(PlaybackAudioSource.MOD))

            assertTrue(manager.urlRefresher.tryBeginUrlRefreshAfterPlaybackError(badHttpStatus, modSong, isOfflineCache = false))
            assertFalse(manager.urlRefresher.tryBeginUrlRefreshAfterPlaybackError(badHttpStatus, modSong, isOfflineCache = false))
            manager.currentMedia.publishAudioInfo(null)
            assertFalse("known from the song too", manager.urlRefresher.tryBeginUrlRefreshAfterPlaybackError(badHttpStatus, modSong, isOfflineCache = false))
        }
    }

    @Test
    fun `bilibili http refresh limit follows the resolved audio source`() = runTest {
        withPlaybackState {
            val neteaseSong = song(518L)
            manager.currentMedia.publishAudioInfo(PlaybackAudioInfo(PlaybackAudioSource.BILIBILI))

            assertTrue(manager.urlRefresher.tryBeginUrlRefreshAfterPlaybackError(badHttpStatus, neteaseSong, isOfflineCache = false))
            assertFalse(manager.urlRefresher.tryBeginUrlRefreshAfterPlaybackError(badHttpStatus, neteaseSong, isOfflineCache = false))
            assertTrue(manager.urlRefresher.tryBeginUrlRefreshAfterPlaybackError(badHttpStatus, neteaseSong, isOfflineCache = true))

            manager.currentMedia.publishAudioInfo(PlaybackAudioInfo(PlaybackAudioSource.NETEASE))

            assertTrue(manager.urlRefresher.tryBeginUrlRefreshAfterPlaybackError(badHttpStatus, neteaseSong, isOfflineCache = false))
        }
    }

    @Test
    fun `cooldown fallback ignores a replaced playback request for the same song`() = runTest {
        withPlaybackState {
            requestCooldownFallback()
            manager.playbackAttempt.advanceRequestToken()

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
            manager.playbackAttempt.advancePositionGeneration()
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
            manager.playbackAttempt.overrideForTest { copy(consecutivePlayFailures = MAX_CONSECUTIVE_FAILURES - 1) }
            requestCooldownFailure()
            manager.playbackAttempt.advanceRequestToken()

            runCurrent()

            assertTrue(commands.isEmpty())
            assertEquals(MAX_CONSECUTIVE_FAILURES - 1, manager.playbackAttempt.consecutivePlayFailures)
        }
    }

    @Test
    fun `cooldown failure cannot advance after a newer seek`() = runTest {
        withPlaybackState {
            requestCooldownFailure()
            manager.playbackAttempt.advancePositionGeneration()
            positionMs = 90_000L
            manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, 90_000L)

            runCurrent()

            assertTrue(commands.isEmpty())
            assertEquals(0, manager.playbackAttempt.consecutivePlayFailures)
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
            manager.playbackAttempt.overrideForTest { copy(pendingMediaLoadActive = true) }
            manager.rememberPendingSeekPosition(12_000L)
            try {
                manager.urlRefresher.refreshCurrentSongUrlImpl(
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
                assertFalse(manager.playbackAttempt.pendingMediaLoadActive)
                assertEquals(null, manager.pendingSeekPositionOrNull())
            } finally {
                pendingIo.cancel()
                manager.playbackAttempt.playJob?.cancel()
                PlaybackTransitionWakeLock.release(manager.playbackRequestToken, "cooldown_test")
                manager.runtimeSession.installForTest(playbackStatsOwner = previousStatsOwner)
            }
        }
    }

    private fun requestCooldownFallback(resume: Boolean = false) {
        manager.urlRefresher.refreshCurrentSongUrlImpl(
            resumePositionMs = 12_000L,
            allowFallback = true,
            reason = "cooldown_test",
            fallbackSeekPositionMs = 12_000L,
            resumePlaybackAfterRefresh = resume
        )
    }

    private fun requestCooldownFailure() {
        manager.urlRefresher.refreshCurrentSongUrlImpl(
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
        val previousAttempt = manager.playbackAttempt.snapshotForTest()
        val previousResumeRequested = manager.resumePlaybackRequested
        val previousRefreshKey = manager.urlRefresh.lastRefreshKey
        val previousRefreshAt = manager.urlRefresh.lastRefreshAtMs
        val previousHttpErrorRefreshRequestToken = manager.urlRefresh.httpErrorRefreshRequestToken
        val previousMediaUrl = manager.currentMedia.mediaUrl.value
        val previousAudioInfo = manager.currentMedia.audioInfo.value
        val previousIndex = manager.currentIndex
        val previousQueue = manager.currentPlaylist
        val previousInitialized = manager.initialized
        val previousPendingSeek = manager.pendingSeekPositionOrNull()
        val previousDuration = manager.playbackDurationFlow.value
        val previousProgressJob = manager.playbackProgressTicker.jobForTest()
        val previousStartupWatchdog = manager.playbackStartupWatchdog.snapshotForTest()
        val previousRuntimeWatchdog = manager.playbackRuntimeWatchdog.snapshotForTest()
        val previousIsPlaying = manager.isPlayingFlow.value
        val previousPlayWhenReady = manager.playWhenReadyFlow.value
        val previousPlaybackState = manager.playerPlaybackStateFlow.value
        val previousMuteVolume = manager.playbackVolume.audioRouteMuteRestoreVolume
        val previousExplicitMute = manager.playbackVolume.audioRouteMuteRequiresExplicitRestore
        val previousMuted = manager.audioRouteMuteSuppressedFlow.value
        val fake = FakeExoPlayer().apply { positionMs = 40_000L }
        PlayerTestEnvironment.install()
        fake.installInto(manager, ApplicationProvider.getApplicationContext<Application>()) {
            try {
                manager.runtimeSession.installForTest(mainScope = backgroundScope)
                manager.runtimeSession.installForTest(ioScope = backgroundScope)
                manager.playbackProgressTicker.restoreForTest(null)
                manager.playbackStartupWatchdog.overrideForTest { copy(job = null) }
                manager.playbackRuntimeWatchdog.overrideForTest { copy(job = null) }
                manager.nowPlaying.publishCurrentSong(song(518L))
                manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, 40_000L)
                manager.playbackAttempt.overrideForTest { copy(requestToken = 10L, positionGeneration = 20L) }
                manager.playbackResume.updateResumeRequested(false)
                manager.playbackAttempt.resetPlayFailures()
                manager.urlRefresh.markRefreshStarted(
                    manager.computeCacheKey(requireNotNull(manager.currentSongFlow.value)),
                    SystemClock.elapsedRealtime()
                )
                manager.urlRefresh.resetHttpErrorRefresh()
                fake.check()
            } finally {
                backgroundScope.coroutineContext.cancelChildren()
                manager.runtimeSession.installForTest(mainScope = previousMainScope, ioScope = previousIoScope)
                manager.nowPlaying.publishCurrentSong(previousSong)
                manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, previousPosition)
                manager.playbackResume.updateResumeRequested(previousResumeRequested)
                manager.urlRefresh.restoreCooldownForTest(previousRefreshKey, previousRefreshAt)
                manager.urlRefresh.resetHttpErrorRefresh()
                previousHttpErrorRefreshRequestToken?.let(manager.urlRefresh::tryClaimHttpErrorRefresh)
                manager.currentMedia.publishMediaUrl(previousMediaUrl)
                manager.currentMedia.publishAudioInfo(previousAudioInfo)
                manager.selectQueueIndex(previousIndex)
                manager.publishCurrentQueue(previousQueue, previousIndex)
                manager.engine.installForTest(initialized = previousInitialized)
                manager.clearPendingSeekPosition()
                previousPendingSeek?.let(manager::rememberPendingSeekPosition)
                manager.playbackProgressOwner.setDuration(previousDuration)
                manager.playbackProgressTicker.restoreForTest(previousProgressJob)
                manager.playbackStartupWatchdog.restoreForTest(previousStartupWatchdog)
                manager.playbackRuntimeWatchdog.restoreForTest(previousRuntimeWatchdog)
                manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, previousIsPlaying)
                manager.nowPlaying.publishPlayWhenReady(previousPlayWhenReady)
                manager.nowPlaying.publishPlayerPlaybackState(previousPlaybackState)
                manager.playbackAttempt.restoreForTest(previousAttempt)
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
