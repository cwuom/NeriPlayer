package moe.ouom.neriplayer.core.player.quality

import kotlinx.coroutines.test.TestScope
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.runtime.quality.PlaybackQualityOwner
import moe.ouom.neriplayer.core.player.runtime.quality.PlaybackQualityPort
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class TrafficAwarePlaybackQualityTest {
    private val preferences = PlayerPreferencesOwner()
    private val owner = PlaybackQualityOwner(TestScope(), mock(PlaybackQualityPort::class.java))
    private val quality = TrafficAwarePlaybackQuality(mock(PlayerEngineHandles::class.java), preferences, owner)

    @Test
    fun `mobile data may play what wifi cached at a higher quality`() {
        choose(default = "lossless", mobile = "standard")

        assertEquals(listOf("lossless"), others(selected = "standard", lowerToo = false))
    }

    @Test
    fun `a lower quality copy is only good enough without a network`() {
        choose(default = "lossless", mobile = "standard")

        assertTrue(others(selected = "lossless", lowerToo = false).isEmpty())
        assertEquals(listOf("standard"), others(selected = "lossless", lowerToo = true))
    }

    @Test
    fun `following the default quality leaves nothing else to try`() {
        choose(default = "lossless", mobile = "standard", follow = true)

        assertTrue(others(selected = "lossless", lowerToo = true).isEmpty())
    }

    @Test
    fun `bilibili and youtube use their own settings`() {
        preferences.updateQuality {
            it.copy(
                mobileDataFollowDefaultAudioQuality = false,
                mobileDataBiliAudioQuality = "low",
                mobileDataYouTubeAudioQuality = "medium"
            )
        }
        owner.setPreferredQuality(PlaybackAudioSource.BILIBILI, "hires")
        owner.setPreferredQuality(PlaybackAudioSource.YOUTUBE_MUSIC, "very_high")

        assertEquals(listOf("hires"), quality.otherPlayableQualities(PlaybackAudioSource.BILIBILI, "low", false))
        assertEquals(listOf("very_high"), quality.otherPlayableQualities(PlaybackAudioSource.YOUTUBE_MUSIC, "medium", false))
        assertTrue(quality.otherPlayableQualities(PlaybackAudioSource.LOCAL, "low", true).isEmpty())
    }

    @Test
    fun `songs of a mod follow the netease setting`() {
        choose(default = "lossless", mobile = "standard")

        assertEquals(listOf("lossless"), quality.otherPlayableQualities(PlaybackAudioSource.MOD, "standard", lowerToo = false))
        assertTrue(quality.otherPlayableQualities(PlaybackAudioSource.MOD, "lossless", lowerToo = false).isEmpty())
        assertEquals(listOf("standard"), quality.otherPlayableQualities(PlaybackAudioSource.MOD, "lossless", lowerToo = true))
    }

    private fun choose(default: String, mobile: String, follow: Boolean = false) {
        owner.setPreferredQuality(PlaybackAudioSource.NETEASE, default)
        preferences.updateQuality {
            it.copy(mobileDataFollowDefaultAudioQuality = follow, mobileDataNeteaseAudioQuality = mobile)
        }
    }

    private fun others(selected: String, lowerToo: Boolean) =
        quality.otherPlayableQualities(PlaybackAudioSource.NETEASE, selected, lowerToo)
}
