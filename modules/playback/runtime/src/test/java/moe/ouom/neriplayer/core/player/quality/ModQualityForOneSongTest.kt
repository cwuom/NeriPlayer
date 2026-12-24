package moe.ouom.neriplayer.core.player.quality

import android.app.Application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModGate
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

/** 模组选的音质只管正在放的这一首 */
class ModQualityForOneSongTest {
    private val gate = object : ModGate {
        override val asksBeforePlay = false
        override val asksBeforeDownload = false
        override val choosesQuality = true
        override suspend fun mayPlay(song: SongItem) = true
        override suspend fun mayDownload(song: SongItem) = true
        override fun downloaded(song: SongItem) = Unit
        override suspend fun quality(song: SongItem, preferred: String, network: TrafficNetworkType) = "hires"
    }
    private var casting = false

    @Test
    fun `the next song and a cast follow the settings`() = runTest {
        val manager = PlayerManager
        val before = manager.engine.applicationForTest
        manager.engine.installForTest(player = manager.engine.playerForTest, application = mock(Application::class.java))
        try {
            val quality = TrafficAwarePlaybackQuality(
                manager.engine, manager.playerPreferences, manager.playbackQualityOwner, casting = { casting }, modGate = { gate }
            )
            val usual = quality.effectiveYouTubeQuality()
            quality.chooseFor(SongItem(1L, "song", "artist", "Netease", 1L, 200_000L, null), asks = true)
            assertNotEquals("very_high", usual)
            assertTrue(quality.isChosenByMod(PlaybackAudioSource.YOUTUBE_MUSIC))
            assertFalse(quality.readForNextSong { quality.isChosenByMod(PlaybackAudioSource.YOUTUBE_MUSIC) })
            assertEquals("very_high", quality.effectiveYouTubeQuality())
            assertEquals(usual, quality.readForNextSong(quality::effectiveYouTubeQuality))
            assertEquals("only while preparing", "very_high", quality.effectiveYouTubeQuality())
            val prepared = quality.forNextSong { withContext(Dispatchers.IO) { quality.effectiveYouTubeQuality() } }
            assertEquals("also on another thread", usual, prepared)
            casting = true
            assertEquals(usual, quality.effectiveYouTubeQuality())
            casting = false
            assertTrue(quality.forgetModChoice())
            assertFalse(quality.isChosenByMod(PlaybackAudioSource.YOUTUBE_MUSIC))
            assertEquals(usual, quality.effectiveYouTubeQuality())
        } finally {
            manager.engine.installForTest(player = manager.engine.playerForTest, application = before)
        }
    }
}
