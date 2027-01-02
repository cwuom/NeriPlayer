package moe.ouom.neriplayer.data.model.playback.effects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioEffectsSoundSectionsTest {
    private val tuned = AudioEffectsSound(
        preampDb = -2f,
        equalizerBandsDb = List(10) { 3f },
        bassDb = 4f,
        stereoWidth = 1.6f,
        reverb = 0.4f,
        outputGainDb = 2f,
        limiterCeilingDb = -3f
    ).withCompressorAmount(0.5f)

    @Test
    fun `switched off sections reach the DSP as defaults but keep their settings`() {
        val off = tuned.copy(toneEnabled = false, spaceEnabled = false)
        val effective = off.effective()

        assertEquals(0f, effective.bassDb)
        assertEquals(1f, effective.stereoWidth)
        assertEquals(0f, effective.reverb)
        assertEquals(List(10) { 3f }, effective.equalizerBandsDb)
        assertTrue(effective.compressorEnabled)
        assertEquals(4f, off.bassDb)
        assertEquals(1.6f, off.stereoWidth)
    }

    @Test
    fun `dynamics off still keeps the default clipping guard`() {
        val effective = tuned.copy(dynamicsEnabled = false).effective()

        assertFalse(effective.compressorEnabled)
        assertEquals(0f, effective.outputGainDb)
        assertTrue(effective.limiterEnabled)
        assertEquals(-1f, effective.limiterCeilingDb)
    }

    @Test
    fun `equalizer off removes bands, preamp and headphone correction`() {
        val withCorrection = tuned.copy(parametricEnabled = true, parametricBands = listOf(ParametricEqBand(gainDb = 5f)))
        val effective = withCorrection.copy(equalizerEnabled = false).effective()

        assertEquals(0f, effective.preampDb)
        assertTrue(effective.equalizerBandsDb.all { it == 0f })
        assertFalse(effective.parametricEnabled)
    }

    @Test
    fun `turning every changed section off lets the player bypass the DSP`() {
        val allOff = tuned.copy(equalizerEnabled = false, toneEnabled = false, spaceEnabled = false, dynamicsEnabled = false)
        assertTrue(allOff.isNeutral())
        assertFalse(tuned.isNeutral())

        val settings = AudioEffectsSettings(main = AudioEffectsProfile(enabled = true, sound = allOff))
        val resolution = settings.resolveDsp(AudioEffectsRuntimeContext(AudioOutputRoute.WIRED))
        assertFalse(resolution.active)
        assertEquals(AudioEffectsInactiveReason.NEUTRAL, resolution.inactiveReason)
    }

    @Test
    fun `DSP parameters follow the section switches`() {
        val settings = AudioEffectsSettings(
            main = AudioEffectsProfile(enabled = true, sound = tuned.copy(toneEnabled = false))
        )
        val params = settings.resolveDsp(AudioEffectsRuntimeContext(AudioOutputRoute.WIRED)).params

        assertEquals(0f, params[NeriDspParams.BASS_GAIN_DB])
        assertEquals(3f, params[NeriDspParams.GRAPHIC_EQ_GAIN_0])
        assertEquals(1.6f, params[NeriDspParams.STEREO_WIDTH])
    }

    @Test
    fun `section defaults reopen the section`() {
        val reset = tuned.copy(spaceEnabled = false).withSectionDefaults(AudioEffectsSoundSection.SPACE)
        assertTrue(reset.spaceEnabled)
        assertEquals(1f, reset.stereoWidth)
        assertEquals(4f, reset.bassDb)
        AudioEffectsSoundSection.entries.forEach { section ->
            assertFalse(tuned.withSectionEnabled(section, false).isSectionEnabled(section))
        }
    }

    @Test
    fun `remembered speed is kept within playable limits`() {
        val normalized = AudioEffectsSettings(storedSpeed = 99f, storedPitch = Float.NaN).normalized()
        assertEquals(4f, normalized.storedSpeed)
        assertEquals(1f, normalized.storedPitch)
    }

    @Test
    fun `next to spatial audio only the space section and the bass step back`() {
        val settings = AudioEffectsSettings(
            main = AudioEffectsProfile(enabled = true, sound = tuned.copy(surround = 0.5f, crossfeed = 0.3f, monoBassHz = 120f, trebleDb = 3f, virtualBass = 0.4f))
        )
        val alone = settings.resolveDsp(AudioEffectsRuntimeContext(AudioOutputRoute.BLUETOOTH)).params
        val beside = settings.resolveDsp(AudioEffectsRuntimeContext(AudioOutputRoute.BLUETOOTH, spatialAudio = true)).params

        val replaced = setOf(
            NeriDspParams.STEREO_WIDTH, NeriDspParams.SURROUND_AMOUNT, NeriDspParams.CROSSFEED_AMOUNT, NeriDspParams.REVERB_AMOUNT, NeriDspParams.MONO_BASS_FREQUENCY_HZ,
            NeriDspParams.BASS_GAIN_DB, NeriDspParams.VIRTUAL_BASS_AMOUNT
        )
        val neutral = neutralDspParams()
        replaced.forEach { assertEquals("parameter $it", neutral[it], beside[it]) }
        alone.indices.filter { alone[it] != beside[it] && it != NeriDspParams.PREAMP_DB }.forEach { assertTrue("parameter $it changed", it in replaced) }
        assertTrue("less is held back without the bass", beside[NeriDspParams.PREAMP_DB] >= alone[NeriDspParams.PREAMP_DB])
        assertEquals("the treble stays", 3f, beside[NeriDspParams.TREBLE_GAIN_DB])
        assertEquals("the stored settings stay", 1.6f, settings.main.sound.stereoWidth)
        assertEquals("the stored settings stay", 4f, settings.main.sound.bassDb)
    }

    @Test
    fun `with nothing but space adjustments the DSP is bypassed next to spatial audio`() {
        val settings = AudioEffectsSettings(main = AudioEffectsProfile(enabled = true, sound = AudioEffectsSound(reverb = 0.4f)))

        assertTrue(settings.resolveDsp(AudioEffectsRuntimeContext(AudioOutputRoute.BLUETOOTH)).active)
        assertFalse(settings.resolveDsp(AudioEffectsRuntimeContext(AudioOutputRoute.BLUETOOTH, spatialAudio = true)).active)
    }

    @Test
    fun `mono, swapped channels and vocal removal are never taken away`() {
        listOf(AudioEffectsSound(mono = true), AudioEffectsSound(swapChannels = true), AudioEffectsSound(vocalRemoval = 0.5f)).forEach {
            val sound = it.copy(stereoWidth = 1.5f)
            assertTrue(sound.remixesChannels)
            assertEquals(sound, sound.besideSpatialAudio())
        }
        assertFalse(tuned.remixesChannels)
        assertFalse("its section is off", AudioEffectsSound(mono = true, spaceEnabled = false).remixesChannels)
    }
}
