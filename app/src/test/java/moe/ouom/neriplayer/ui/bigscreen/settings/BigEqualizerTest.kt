package moe.ouom.neriplayer.ui.bigscreen.settings

import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsOutput
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsPresetIds
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSettings
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSound
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import moe.ouom.neriplayer.data.model.playback.effects.profileFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BigEqualizerTest {
    @Test
    fun oneStepIsOneDecibelAndStopsAtTheLimit() {
        val half = AudioEffectsSound(equalizerEnabled = false, equalizerBandsDb = listOf(0f, 2.5f, 12f, -12f))
        assertEquals(listOf(0f, 4f, 12f, -12f), half.withBandStepped(1, 1).equalizerBandsDb)
        assertEquals(listOf(0f, 2.5f, 12f, -12f), half.withBandStepped(2, 1).equalizerBandsDb)
        assertEquals(listOf(0f, 2.5f, 12f, -12f), half.withBandStepped(3, -1).equalizerBandsDb)
        assertTrue(half.withBandStepped(0, 1).equalizerEnabled)
    }

    @Test
    fun changingABandTurnsTheSoundIntoACustomOne() {
        val output = AudioEffectsOutput(AudioOutputRoute.entries.first())
        val profile = AudioEffectsSettings().withCustomSound(output) { it.withBandStepped(0, -1) }.profileFor(output.route, output.deviceKey)
        assertTrue(profile.enabled)
        assertEquals(AudioEffectsPresetIds.CUSTOM, profile.presetId)
        assertEquals(-1f, profile.sound.equalizerBandsDb.first())
    }
}
