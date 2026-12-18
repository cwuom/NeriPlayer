package moe.ouom.neriplayer.ui.screen.tab.settings.audio

import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsBuiltInPresets
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsInactiveReason
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsProfile
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsRuntimeStats
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSettings
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSound
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import moe.ouom.neriplayer.R as AppR

class AudioEffectsPresentationTest {
    @Test
    fun `binding title omits only a leading output prefix and keeps hyphenated model names`() {
        assertEquals("ECHO", deviceBindingLabel(AudioOutputRoute.USB, "USB-Audio-ECHO"))
        assertEquals("ECHO-Pro", deviceBindingLabel(AudioOutputRoute.USB, "usb-audio-ECHO-Pro"))
        assertEquals("ECHO", deviceBindingLabel(AudioOutputRoute.USB, "USB-ECHO"))
        assertEquals("TV-Pro", deviceBindingLabel(AudioOutputRoute.HDMI, "HDMI-ARC-TV-Pro"))
        assertEquals("WH-1000XM5", deviceBindingLabel(AudioOutputRoute.BLUETOOTH, "Bluetooth-WH-1000XM5"))
        assertEquals("WH-1000XM5", deviceBindingLabel(AudioOutputRoute.BLUETOOTH, "WH-1000XM5"))
        assertEquals("USB-Audio-", deviceBindingLabel(AudioOutputRoute.USB, "USB-Audio-"))
    }

    @Test
    fun `USB binding title strips spaced audio prefixes without splitting the model`() {
        val route = AudioOutputRoute.USB
        assertEquals("ECHO-B", deviceBindingLabel(route, "USB-Audio - ECHO-B"))
        assertEquals("ECHO-B", deviceBindingLabel(route, "Audio - ECHO-B"))
        assertEquals("ECHO", deviceBindingLabel(route, "USB - Audio - ECHO"))
        assertEquals("ECHO", deviceBindingLabel(route, "USB Audio - ECHO"))
        assertEquals("Audio-Technica AT-2020", deviceBindingLabel(route, "Audio-Technica AT-2020"))
        assertEquals("Audio-Technica AT-2020", deviceBindingLabel(route, "USB-Audio - Audio-Technica AT-2020"))
        assertEquals("Audio - ", deviceBindingLabel(route, "Audio - "))
    }

    @Test
    fun `every built in preset has a display name`() {
        AudioEffectsBuiltInPresets.forEach { preset ->
            assertNotNull(preset.id, audioEffectsPresetNameRes(preset.id))
        }
        assertEquals(5, AudioEffectsPresetTabs.size)
    }

    @Test
    fun `status explains why processing is skipped`() {
        assertEquals(
            AudioEffectsStatus.Processing("48 kHz", "0.4%"),
            resolveAudioEffectsStatus(AudioEffectsRuntimeStats(active = true, sampleRate = 48_000, cpuLoadPercent = 0.42f))
        )
        val expected = mapOf(
            AudioEffectsInactiveReason.DISABLED to AppR.string.audio_effects_status_disabled,
            AudioEffectsInactiveReason.NEUTRAL to AppR.string.audio_effects_status_neutral,
            AudioEffectsInactiveReason.USB_EXCLUSIVE to AppR.string.audio_effects_status_usb,
            AudioEffectsInactiveReason.UNSUPPORTED_FORMAT to AppR.string.audio_effects_status_unsupported,
            AudioEffectsInactiveReason.NATIVE_UNAVAILABLE to AppR.string.audio_effects_status_native_unavailable,
            AudioEffectsInactiveReason.PROCESSING_FAILED to AppR.string.audio_effects_status_processing_failed
        )
        expected.forEach { (reason, res) ->
            assertEquals(
                AudioEffectsStatus.Bypassed(res),
                resolveAudioEffectsStatus(AudioEffectsRuntimeStats(active = false, inactiveReason = reason))
            )
        }
        assertTrue(shouldShowLimiterNotice(AudioEffectsRuntimeStats(active = true, limiterReductionDb = 1f)))
        assertFalse(shouldShowLimiterNotice(AudioEffectsRuntimeStats(active = true, limiterReductionDb = 0.2f)))
    }

    @Test
    fun `values are formatted for humans`() {
        assertEquals("44.1 kHz", formatSampleRateKhz(44_100))
        assertEquals("48 kHz", formatSampleRateKhz(48_000))
        // 旧实现把 22050/11025 压成 "22 kHz"/"11 kHz", 丢掉真实的亚 kHz 部分
        assertEquals("22.05 kHz", formatSampleRateKhz(22_050))
        assertEquals("11.025 kHz", formatSampleRateKhz(11_025))
        assertEquals("500 Hz", formatSampleRateKhz(500))
        assertEquals("0 Hz", formatSampleRateKhz(0))
        assertEquals("<0.1%", formatCpuLoad(0.05f))
        assertEquals("+3.5 dB", formatSignedDb(3.46f))
        assertEquals("-2.0 dB", formatSignedDb(-2f))
        assertEquals("0 dB", formatSignedDb(0.01f))
        assertEquals("150%", formatPercent(1.5f))
        assertEquals("120 Hz", formatFrequency(120f))
        assertEquals("2.5 kHz", formatFrequency(2_500f))
        assertEquals("4.0:1", formatRatio(4f))
        assertEquals("+2.0", formatSemitones(2f))
        assertEquals("1.25x", formatMultiplier(1.25f))
    }

    @Test
    fun `slider snapping lands on steps and returns to zero easily`() {
        assertEquals(0f, snapToStep(0.2f, 0.5f))
        assertEquals(1.5f, snapToStep(1.4f, 0.5f))
        assertEquals(-3f, snapToStep(-3.1f, 0.5f))
    }

    @Test
    fun `frequency slider uses a reversible log scale`() {
        assertEquals(0f, frequencyToSlider(20f), 0.0001f)
        assertEquals(1f, frequencyToSlider(20_000f), 0.0001f)
        assertEquals(1_000f, sliderToFrequency(frequencyToSlider(1_000f)), 10f)
        assertEquals(20f, sliderToFrequency(-1f))
    }

    @Test
    fun `graph geometry maps bands and gains both ways`() {
        val geometry = EqualizerGraphGeometry(width = 1_030f, height = 240f, left = 30f, top = 20f, bottom = 20f)
        assertEquals(80f, geometry.bandX(0), 0.01f)
        assertEquals(0, geometry.nearestBand(10f))
        assertEquals(9, geometry.nearestBand(2_000f))
        assertEquals(geometry.bandX(5), geometry.frequencyX(1_000f), 0.01f)
        assertEquals(120f, geometry.dbY(0f), 0.01f)
        assertEquals(20f, geometry.dbY(30f), 0.01f)
        assertEquals(6f, geometry.yDb(geometry.dbY(6f)), 0.01f)
        assertEquals(0f, geometry.yDb(121f), 0.01f)
    }

    @Test
    fun `only touches near a dot grab a band and drags move relative to the finger`() {
        val geometry = EqualizerGraphGeometry(width = 1_030f, height = 240f, left = 30f, top = 20f, bottom = 20f)
        val bands = List(10) { 0f }.toMutableList().apply { this[2] = 6f }

        assertEquals(0, geometry.handleAt(80f, 120f, bands, radius = 20f))
        assertEquals(2, geometry.handleAt(282f, geometry.dbY(6f) + 10f, bands, radius = 20f))
        assertNull(geometry.handleAt(282f, geometry.dbY(0f), bands, radius = 20f))
        assertNull(geometry.handleAt(130f, 120f, bands, radius = 20f))

        assertEquals(6f, geometry.dragGain(6f, 0f), 0.001f)
        assertEquals(7f, geometry.dragGain(6f, 200f / 24f), 0.001f)
        assertEquals(12f, geometry.dragGain(6f, 10_000f), 0.001f)
        assertEquals(0f, geometry.dragGain(0.5f, -4f), 0.001f)
    }

    @Test
    fun `enabling per device sound seeds the current device from the shared sound`() {
        val shared = AudioEffectsProfile(enabled = true, presetId = "rock", sound = AudioEffectsSound(bassDb = 3f))
        val settings = AudioEffectsSettings(main = shared)

        val enabled = settings.withPerOutput(true, AudioOutputRoute.BLUETOOTH)
        assertTrue(enabled.perOutputEnabled)
        assertEquals(shared, enabled.outputProfiles["bluetooth"])

        val reenabled = enabled.copy(outputProfiles = mapOf("bluetooth" to AudioEffectsProfile()))
            .withPerOutput(true, AudioOutputRoute.BLUETOOTH)
        assertEquals(AudioEffectsProfile(), reenabled.outputProfiles["bluetooth"])
        assertFalse(enabled.withPerOutput(false, AudioOutputRoute.BLUETOOTH).perOutputEnabled)
    }

    @Test
    fun `route and preset tab labels cover every option`() {
        AudioOutputRoute.entries.forEach { assertTrue(it.labelRes() != 0) }
        AudioEffectsPresetTabs.forEach { assertTrue(it.tabLabelRes() != 0) }
        assertEquals("user_42", newUserPresetId(42L))
    }
}
