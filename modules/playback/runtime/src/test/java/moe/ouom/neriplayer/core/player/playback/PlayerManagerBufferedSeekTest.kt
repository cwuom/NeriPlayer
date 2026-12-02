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
            assertNull(manager.urlRefreshController.currentSemantics())
            assertNull(manager.pendingSeekPositionOrNull())
            assertSame(loadedItem, fake.mediaItem)
            assertEquals(cacheKey, fake.mediaItem?.localConfiguration?.customCacheKey)
            assertEquals(streamUrl, manager._currentMediaUrl.value)
        }
    }

    @Test fun outsideBufferStillRequestsYouTubeRecovery() = runTest {
        withPlayback { fake ->
            manager.seekTo(650_000L)

            assertEquals(listOf("seekTo(650000)"), fake.commands)
            assertNotNull(manager.urlRefreshController.currentSemantics())
            assertEquals(650_000L, manager.pendingSeekPositionOrNull())
        }
    }

    @Test fun anotherMediaItemCannotBorrowTheReportedBuffer() = runTest {
        withPlayback { fake ->
            fake.mediaItem = MediaItem.fromUri("https://example.invalid/other-song.webm")

            manager.seekTo(350_000L)

            assertNotNull(manager.urlRefreshController.currentSemantics())
        }
    }

    @Test fun anUnloadedGenerationCannotBorrowTheReportedBuffer() = runTest {
        withPlayback {
            manager.loadedMediaRequestToken = 9L

            manager.seekTo(350_000L)

            assertNotNull(manager.urlRefreshController.currentSemantics())
        }
    }

    @Test fun missingMediaCannotBorrowTheReportedBuffer() = runTest {
        withPlayback { fake ->
            fake.mediaItem = null

            manager.seekTo(350_000L)

            assertNotNull(manager.urlRefreshController.currentSemantics())
        }
    }

    private fun TestScope.withPlayback(block: (FakeExoPlayer) -> Unit) {
        val previousMainScope = manager.mainScope
        val previousIoScope = manager.ioScope
        val previousInitialized = manager.initialized
        val previousSong = manager._currentSongFlow.value
        val previousPosition = manager.playbackPositionFlow.value
        val previousRequest = manager.playbackRequestToken
        val previousLoadedRequest = manager.loadedMediaRequestToken
        val previousPositionGeneration = manager.playbackPositionGeneration
        val previousPendingLoad = manager.pendingMediaLoadActive
        val previousPendingPosition = manager.pendingMediaLoadPositionMs
        val previousPendingSeek = manager.pendingSeekPositionOrNull()
        val previousMediaUrl = manager._currentMediaUrl.value
        val previousRefreshKey = manager.lastUrlRefreshKey
        val previousRefreshAt = manager.lastUrlRefreshAtMs
        val previousRememberProgress = manager.rememberLongFormPlaybackProgressEnabled
        val previousLyricon = manager.lyriconEnabled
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
                manager.urlRefreshController.cancelCurrent()
                manager.mainScope = backgroundScope
                manager.ioScope = backgroundScope
                manager.initialized = true
                manager._currentSongFlow.value = song
                manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, 120_000L)
                manager.playbackRequestToken = 10L
                manager.loadedMediaRequestToken = 10L
                manager.playbackPositionGeneration = 20L
                manager.pendingMediaLoadActive = false
                manager.pendingMediaLoadPositionMs = 120_000L
                manager.clearPendingSeekPosition()
                manager._currentMediaUrl.value = streamUrl
                manager.rememberLongFormPlaybackProgressEnabled = false
                manager.lyriconEnabled = false
                manager.playbackStatsOwner = mock(PlaybackStatsOwner::class.java)
                block(fake)
            } finally {
                manager.urlRefreshController.cancelCurrent()
                backgroundScope.coroutineContext.cancelChildren()
                manager.mainScope = previousMainScope
                manager.ioScope = previousIoScope
                manager.initialized = previousInitialized
                manager._currentSongFlow.value = previousSong
                manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, previousPosition)
                manager.playbackRequestToken = previousRequest
                manager.loadedMediaRequestToken = previousLoadedRequest
                manager.playbackPositionGeneration = previousPositionGeneration
                manager.pendingMediaLoadActive = previousPendingLoad
                manager.pendingMediaLoadPositionMs = previousPendingPosition
                manager.clearPendingSeekPosition()
                previousPendingSeek?.let(manager::rememberPendingSeekPosition)
                manager._currentMediaUrl.value = previousMediaUrl
                manager.lastUrlRefreshKey = previousRefreshKey
                manager.lastUrlRefreshAtMs = previousRefreshAt
                manager.rememberLongFormPlaybackProgressEnabled = previousRememberProgress
                manager.lyriconEnabled = previousLyricon
                manager.playbackStatsOwner = previousStats
                PlayerTestEnvironment.reset()
            }
        }
    }
}
