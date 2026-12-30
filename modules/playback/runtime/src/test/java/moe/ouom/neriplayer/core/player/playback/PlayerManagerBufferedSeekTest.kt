@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.playback

import android.app.Application
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.lyrics.FloatingLyricsOverlayManager
import moe.ouom.neriplayer.core.player.lyrics.floating.FloatingLyricsContent
import moe.ouom.neriplayer.core.player.lyrics.floating.island.SideLyricsIslandView
import moe.ouom.neriplayer.core.player.runtime.stats.PlaybackStatsOwner
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.core.player.usb.recovery.UsbExclusiveLivenessOwner
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsSideIsland
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowWindowManagerImpl
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import java.time.Duration

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class PlayerManagerBufferedSeekTest {
    private val manager = PlayerManager
    private val streamUrl = "https://rr1.googlevideo.com/videoplayback?source=youtube&mime=audio%2Fwebm&pot=resolved&expire=1"
    private val cacheKey = "ytmusic-buffered-video-high"

    @Test fun backwardSeekBeforeFirstProgressUsesTheNewPositionOnlyForDirectPlayback() = runTest {
        withPlayback { fake ->
            val uri = "file:///music/book.mp3"
            manager.nowPlaying.publishCurrentSong(SongItem(7L, "Book", "Author", "", 0L, 3_600_000L, null, mediaUri = uri))
            manager.currentMedia.publishMediaUrl(uri)
            fake.mediaItem = MediaItem.fromUri(uri)
            fake.durationMs = 3_600_000L
            fake.positionMs = 1_800_000L
            manager.playbackAttempt.resetProgressBaseline(fake.positionMs)
            advanceTimeBy(200L)
            assertBackgroundProgressAfterSeek(fake)

            manager.seekTo(200_000L)
            assertTrue(manager.playbackAttempt.progressAdvanceReported)
            assertEquals(300_000L, manager.playbackAttempt.progressBaselinePositionMs)
            manager.playbackAttempt.resetProgressBaseline(200_000L)
            manager.playbackAttempt.overrideForTest { copy(pendingMediaLoadActive = true) }
            manager.seekTo(100_000L)
            assertEquals(200_000L, fake.positionMs)
            assertEquals(200_000L, manager.playbackAttempt.progressBaselinePositionMs)
        }
    }

    /** 不带定位信息的文件跳不过去，播放器会从头播起 */
    @Test fun aSeekThatStartsFromTheBeginningInsteadIsStillConfirmedAsPlaying() = runTest {
        withPlayback { fake ->
            manager.playbackAttempt.resetProgressBaseline(0L)
            whileTickingInTheBackground(fake) {
                manager.seekTo(300_000L)
                fake.playbackState = Player.STATE_BUFFERING
                manager.progressUpdates.startProgressUpdates()
                runCurrent()

                fake.playbackState = Player.STATE_READY
                fake.isPlaying = true
                fake.positionMs = 0L
                advanceTimeBy(250L)
                runCurrent()
                fake.positionMs = 500L
                advanceTimeBy(80L)
                runCurrent()
                assertFalse("half a second is not enough", manager.playbackAttempt.progressAdvanceReported)
                fake.positionMs++
                advanceTimeBy(80L)
                runCurrent()
                assertTrue("the music plays but counts as not started", manager.playbackAttempt.progressAdvanceReported)
                assertTrue("a later stall goes unnoticed", manager.playbackRuntimeWatchdog.isRunning())
            }
        }
    }

    private fun TestScope.assertBackgroundProgressAfterSeek(fake: FakeExoPlayer) = whileTickingInTheBackground(fake) {
        manager.seekTo(300_000L)
        assertEquals(300_000L, fake.positionMs)
        fake.playbackState = Player.STATE_BUFFERING
        manager.progressUpdates.startProgressUpdates()
        runCurrent()
        assertFalse(manager.playbackAttempt.progressAdvanceReported)

        fake.playbackState = Player.STATE_READY
        fake.isPlaying = true
        fake.positionMs = 300_500L
        manager.progressUpdates.startProgressUpdates()
        runCurrent()
        assertFalse(manager.playbackAttempt.progressAdvanceReported)
        fake.positionMs++
        advanceTimeBy(80L)
        runCurrent()
        assertTrue(manager.playbackAttempt.progressAdvanceReported)
        assertEquals(300_501L, manager.playbackRuntimeWatchdog.snapshotForTest().lastProgressPositionMs)
        assertTrue(manager.playbackRuntimeWatchdog.isRunning())

        fake.positionMs += 3_000L
        advanceTimeBy(2_999L)
        runCurrent()
        assertEquals(300_501L, manager.playbackPositionFlow.value)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(fake.positionMs, manager.playbackPositionFlow.value)
    }

    private fun whileTickingInTheBackground(fake: FakeExoPlayer, block: () -> Unit) {
        val liveness = manager.usbExclusiveLivenessOwner
        val visible = manager.engine.interactiveNowPlayingVisible
        val resume = manager.resumePlaybackRequested
        val duration = manager.playbackProgressOwner.duration.value
        val startup = manager.playbackStartupWatchdog.snapshotForTest()
        val runtime = manager.playbackRuntimeWatchdog.snapshotForTest()
        val schedule = manager.statePersistence.replaceScheduleForTest { _, _, _ -> }
        try {
            manager.runtimeSession.installForTest(usbExclusiveLivenessOwner = mock(UsbExclusiveLivenessOwner::class.java))
            manager.updateInteractiveNowPlayingVisible(false)
            manager.playbackResume.updateResumeRequested(true)
            fake.playWhenReady = true
            block()
        } finally {
            manager.progressUpdates.stopProgressUpdatesImpl()
            manager.playbackRuntimeWatchdog.restoreForTest(runtime)
            manager.playbackStartupWatchdog.restoreForTest(startup)
            manager.playbackProgressOwner.setDuration(duration)
            manager.playbackProgressOwner.resetStatsClock()
            manager.playbackResume.updateResumeRequested(resume)
            manager.updateInteractiveNowPlayingVisible(visible)
            manager.runtimeSession.installForTest(usbExclusiveLivenessOwner = liveness)
            manager.statePersistence.replaceScheduleForTest(schedule)
        }
    }

    @Test fun bufferedYouTubeSeekKeepsTheLoadedRepresentationEvenNearExpiry() = runTest {
        withPlayback { fake ->
            val loadedItem = fake.mediaItem

            manager.seekTo(350_000L)

            assertEquals(listOf("seekTo(350000)"), fake.commands)
            assertNull(manager.urlRefresh.inFlightSemantics())
            assertNull(manager.pendingSeekPositionOrNull())
            assertSame(loadedItem, fake.mediaItem)
            assertEquals(cacheKey, fake.mediaItem?.localConfiguration?.customCacheKey)
            assertEquals(streamUrl, manager.currentMedia.mediaUrl.value)
        }
    }

    @Test fun outsideBufferStillRequestsYouTubeRecovery() = runTest {
        withPlayback { fake ->
            manager.playbackAttempt.resetProgressBaseline(fake.positionMs)
            manager.seekTo(650_000L)

            assertEquals(120_000L, manager.playbackAttempt.progressBaselinePositionMs)
            assertEquals(listOf("seekTo(650000)"), fake.commands)
            assertNotNull(manager.urlRefresh.inFlightSemantics())
            assertEquals(650_000L, manager.pendingSeekPositionOrNull())
        }
    }

    @Test fun anotherMediaItemCannotBorrowTheReportedBuffer() = runTest {
        withPlayback { fake ->
            fake.mediaItem = MediaItem.fromUri("https://example.invalid/other-song.webm")

            manager.seekTo(350_000L)

            assertNotNull(manager.urlRefresh.inFlightSemantics())
        }
    }

    @Test fun anUnloadedGenerationCannotBorrowTheReportedBuffer() = runTest {
        withPlayback {
            manager.playbackAttempt.overrideForTest { copy(loadedMediaRequestToken = 9L) }

            manager.seekTo(350_000L)

            assertNotNull(manager.urlRefresh.inFlightSemantics())
        }
    }

    @Test fun missingMediaCannotBorrowTheReportedBuffer() = runTest {
        withPlayback { fake ->
            fake.mediaItem = null

            manager.seekTo(350_000L)

            assertNotNull(manager.urlRefresh.inFlightSemantics())
        }
    }

    @Test fun seekingToTheLastReportedPositionStillMovesAPausedIsland() = runTest {
        withPlayback {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val overlay = FloatingLyricsOverlayManager
            ShadowSettings.setCanDrawOverlays(true)
            overlay.initialize(app)
            try {
                overlay.updatePreferences(
                    FloatingLyricsPreferences(enabled = true, sideIsland = FloatingLyricsSideIsland(enabled = true))
                )
                overlay.updateContent(FloatingLyricsContent(songKey = "song", lyric = "这一句"))
                overlay.updateLyricClock(120_000L, isPlaying = true, speed = 1f)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
                overlay.updateLyricClock(120_000L, isPlaying = false, speed = 1f)
                val windows = Shadow.extract<ShadowWindowManagerImpl>(app.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
                val island = windows.views.single() as SideLyricsIslandView
                assertEquals(124_000L, island.clock.positionAt(SystemClock.elapsedRealtime()))

                manager.seekTo(120_000L)

                assertEquals(120_000L, manager.playbackPositionFlow.value)
                assertEquals(120_000L, island.clock.positionAt(SystemClock.elapsedRealtime()))
            } finally {
                overlay.release()
            }
        }
    }

    private fun TestScope.withPlayback(block: (FakeExoPlayer) -> Unit) {
        val previousMainScope = manager.mainScope
        val previousIoScope = manager.ioScope
        val previousInitialized = manager.initialized
        val previousSong = manager.currentSongFlow.value
        val previousPosition = manager.playbackPositionFlow.value
        val previousAttempt = manager.playbackAttempt.snapshotForTest()
        val previousPendingSeek = manager.pendingSeekPositionOrNull()
        val previousMediaUrl = manager.currentMedia.mediaUrl.value
        val previousRefreshKey = manager.urlRefresh.lastRefreshKey
        val previousRefreshAt = manager.urlRefresh.lastRefreshAtMs
        val previousRememberProgress = manager.playerPreferences.behavior.rememberLongFormPlaybackProgressEnabled
        val previousLyricon = manager.playerPreferences.lyricOutput.lyriconEnabled
        val previousStats = manager.playbackStatsOwner
        val song = SongItem(42L, "Long audio", "Artist", "Album", 1L, 1_800_000L, null,
            mediaUri = "https://music.youtube.com/watch?v=buffered-video", channelId = "youtubeMusic", audioId = "buffered-video")
        val fake = FakeExoPlayer().apply {
            playbackState = Player.STATE_READY
            positionMs = 120_000L
            durationMs = 1_800_000L
            mediaItem = MediaItem.Builder().setMediaId("buffered-video").setUri(streamUrl).setCustomCacheKey(cacheKey).build()
        }
        `when`(fake.player.bufferedPosition).thenReturn(600_000L)
        PlayerTestEnvironment.install()
        fake.installInto(manager) {
            try {
                manager.urlRefresh.cancelInFlight()
                manager.runtimeSession.installForTest(mainScope = backgroundScope, ioScope = backgroundScope)
                manager.engine.installForTest(initialized = true)
                manager.nowPlaying.publishCurrentSong(song)
                manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, 120_000L)
                manager.playbackAttempt.overrideForTest {
                    copy(
                        requestToken = 10L,
                        loadedMediaRequestToken = 10L,
                        positionGeneration = 20L,
                        pendingMediaLoadActive = false,
                        pendingMediaLoadPositionMs = 120_000L
                    )
                }
                manager.clearPendingSeekPosition()
                manager.currentMedia.publishMediaUrl(streamUrl)
                manager.playerPreferences.updateBehavior { current -> current.copy(rememberLongFormPlaybackProgressEnabled = false) }
                manager.playerPreferences.updateLyricOutput { current -> current.copy(lyriconEnabled = false) }
                manager.runtimeSession.installForTest(playbackStatsOwner = mock(PlaybackStatsOwner::class.java))
                block(fake)
            } finally {
                manager.urlRefresh.cancelInFlight()
                backgroundScope.coroutineContext.cancelChildren()
                manager.runtimeSession.installForTest(mainScope = previousMainScope, ioScope = previousIoScope)
                manager.engine.installForTest(initialized = previousInitialized)
                manager.nowPlaying.publishCurrentSong(previousSong)
                manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, previousPosition)
                manager.playbackAttempt.restoreForTest(previousAttempt)
                manager.clearPendingSeekPosition()
                previousPendingSeek?.let(manager::rememberPendingSeekPosition)
                manager.currentMedia.publishMediaUrl(previousMediaUrl)
                manager.urlRefresh.restoreCooldownForTest(previousRefreshKey, previousRefreshAt)
                manager.playerPreferences.updateBehavior { current -> current.copy(rememberLongFormPlaybackProgressEnabled = previousRememberProgress) }
                manager.playerPreferences.updateLyricOutput { current -> current.copy(lyriconEnabled = previousLyricon) }
                manager.runtimeSession.installForTest(playbackStatsOwner = previousStats)
                PlayerTestEnvironment.reset()
            }
        }
    }
}
