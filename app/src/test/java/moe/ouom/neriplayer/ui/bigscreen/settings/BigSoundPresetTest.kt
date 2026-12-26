package moe.ouom.neriplayer.ui.bigscreen.settings

import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsBuiltInPresets
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsOutput
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsPresetIds
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSettings
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BigSoundPresetTest {
    private val output = AudioEffectsOutput(AudioOutputRoute.entries.first())

    @Test
    fun `choosing a style switches the effects on`() {
        val preset = AudioEffectsBuiltInPresets.last { it.id != AudioEffectsPresetIds.CUSTOM }
        val profile = AudioEffectsSettings().withPreset(preset.id, output).main
        assertTrue(profile.enabled)
        assertEquals(preset.id, profile.presetId)
    }

    @Test
    fun `an unknown style switches the effects off`() {
        val on = AudioEffectsSettings().withPreset(AudioEffectsBuiltInPresets.last { it.id != AudioEffectsPresetIds.CUSTOM }.id, output)
        assertFalse(on.withPreset("missing", output).main.enabled)
    }
}
