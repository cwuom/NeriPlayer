package moe.ouom.neriplayer.core.player.policy.command

import moe.ouom.neriplayer.data.model.playback.PlaybackSoundConfig
import moe.ouom.neriplayer.data.model.playback.normalizePlaybackSpeed
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerManagerPlaybackSoundConfigTest {

    @Test
    fun `listen together sync rate is applied on top of persisted playback config`() {
        val baseConfig = PlaybackSoundConfig(
            speed = 1.25f,
            pitch = 1.1f,
            volumeBalance = -0.4f,
            volumeNormalizationEnabled = true
        )

        val effectiveConfig = resolvePlaybackSoundConfigForEngine(
            baseConfig = baseConfig,
            listenTogetherSyncPlaybackRate = 1.03f
        )

        assertEquals(normalizePlaybackSpeed(1.25f * 1.03f), effectiveConfig.speed, 0.0001f)
        assertEquals(baseConfig.pitch, effectiveConfig.pitch, 0.0001f)
        assertEquals(baseConfig.volumeBalance, effectiveConfig.volumeBalance, 0.0001f)
        assertEquals(baseConfig.volumeNormalizationEnabled, effectiveConfig.volumeNormalizationEnabled)
    }

    @Test
    fun `listen together sync rate is clamped before applying playback speed`() {
        val effectiveConfig = resolvePlaybackSoundConfigForEngine(
            baseConfig = PlaybackSoundConfig(speed = 1.0f),
            listenTogetherSyncPlaybackRate = 1.5f
        )

        assertEquals(1.05f, effectiveConfig.speed, 0.0001f)
    }

    @Test
    fun `usb exclusive keeps channel balance and disables rate and loudness processing`() {
        val effectiveConfig = resolvePlaybackSoundConfigForEngine(
            baseConfig = PlaybackSoundConfig(
                speed = 1.25f,
                pitch = 0.9f,
                volumeBalance = 0.4f,
                volumeNormalizationEnabled = true
            ),
            listenTogetherSyncPlaybackRate = 1.03f,
            usbExclusivePlaybackEnabled = true
        )

        assertEquals(1.0f, effectiveConfig.speed, 0.0001f)
        assertEquals(1.0f, effectiveConfig.pitch, 0.0001f)
        assertEquals(0.4f, effectiveConfig.volumeBalance, 0.0001f)
        assertEquals(false, effectiveConfig.volumeNormalizationEnabled)
    }
}
