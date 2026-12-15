package moe.ouom.neriplayer.core.player.quality

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerManagerTrafficQualityExtensionsTest {

    @Test
    fun `effectiveYouTubeQuality falls back before player manager initialization`() {
        val previousQuality = PlayerManager.playbackQualityOwner.youtubePreferredQuality
        PlayerManager.playbackQualityOwner.setPreferredQuality(PlaybackAudioSource.YOUTUBE_MUSIC, "very_high")
        try {
            assertEquals("very_high", PlayerManager.trafficAwarePlaybackQuality.effectiveYouTubeQuality())
        } finally {
            PlayerManager.playbackQualityOwner.setPreferredQuality(PlaybackAudioSource.YOUTUBE_MUSIC, previousQuality)
        }
    }
}
