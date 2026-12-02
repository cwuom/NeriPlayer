@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.runtime.stats.PlaybackStatsOwner
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class PlayerManagerBufferedSeekTest {
    private val manager = PlayerManager
    private val streamUrl = "https://rr1.googlevideo.com/videoplayback?source=youtube&mime=audio%2Fwebm&pot=resolved&expire=1"
    private val cacheKey = "ytmusic-buffered-video-high"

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
            manager.seekTo(650_000L)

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
                manager.playbackAttempt.overrideForTest {
                    copy(
                        requestToken = previousAttempt.requestToken,
                        loadedMediaRequestToken = previousAttempt.loadedMediaRequestToken,
                        positionGeneration = previousAttempt.positionGeneration,
                        pendingMediaLoadActive = previousAttempt.pendingMediaLoadActive,
                        pendingMediaLoadPositionMs = previousAttempt.pendingMediaLoadPositionMs
                    )
                }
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
