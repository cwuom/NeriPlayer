package moe.ouom.neriplayer.core.player.audio.effects

import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsInactiveReason
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsResolution
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import moe.ouom.neriplayer.data.model.playback.effects.NeriDspParams
import moe.ouom.neriplayer.data.model.playback.effects.neutralDspParams
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class AudioEffectsRuntimeStateTest {
    @After
    fun restoreInactiveState() {
        AudioEffectsRuntimeState.publishEngineStats(AudioEffectsEngineStats(0L, 0L, 0f, 0f, 0))
        AudioEffectsRuntimeState.publish(inactive(), inactive(), usbNativeAllowed = false, route = AudioOutputRoute.SPEAKER)
        AudioEffectsRuntimeState.publishPathState(sinkReason = null, nativeAvailable = true)
    }

    @Test
    fun `engine stats racing a settings publish keep the settings fields`() {
        val active = AudioEffectsResolution(active = true, params = neutralDspParams(), inactiveReason = null)
        AudioEffectsRuntimeState.publish(active, active, usbNativeAllowed = false, route = AudioOutputRoute.WIRED)
        var interleaved = false
        val engineStats = mock(AudioEffectsEngineStats::class.java)
        `when`(engineStats.sampleRate).thenReturn(48_000)
        `when`(engineStats.cpuLoadPercent).thenAnswer {
            // 引擎统计读到旧统计之后、写回之前，设置侧关闭了音效
            if (!interleaved) {
                interleaved = true
                AudioEffectsRuntimeState.publish(inactive(), inactive(), usbNativeAllowed = false, route = AudioOutputRoute.SPEAKER)
            }
            12f
        }

        AudioEffectsRuntimeState.publishEngineStats(engineStats)

        val stats = AudioEffectsRuntimeState.stats.value
        assertTrue(interleaved)
        assertFalse(stats.active)
        assertEquals(AudioEffectsInactiveReason.DISABLED, stats.inactiveReason)
        assertEquals(AudioOutputRoute.SPEAKER, stats.route)
        assertEquals(48_000, stats.sampleRate)
    }

    @Test
    fun `turning mono off can be seen while everything else stays the same`() {
        val equalizer = neutralDspParams()
        val mono = neutralDspParams().also { it[NeriDspParams.MONO_MIX] = 1f }
        fun publish(params: FloatArray) = AudioEffectsResolution(active = true, params = params, inactiveReason = null)
            .let { AudioEffectsRuntimeState.publish(it, it, usbNativeAllowed = false, route = AudioOutputRoute.WIRED) }

        publish(mono)
        val stats = AudioEffectsRuntimeState.stats.value
        assertTrue(AudioEffectsRuntimeState.remixing.value)
        publish(equalizer)
        assertEquals(stats, AudioEffectsRuntimeState.stats.value)
        assertFalse(AudioEffectsRuntimeState.remixing.value)
    }

    @Test
    fun `every published set of parameters has its own generation`() {
        val active = AudioEffectsResolution(active = true, params = neutralDspParams(), inactiveReason = null)
        val generations = (1..3).flatMap {
            AudioEffectsRuntimeState.publish(active, inactive(), usbNativeAllowed = false, route = AudioOutputRoute.WIRED)
            AudioEffectsRuntimeState.current().let { now -> listOf(now.generation, checkNotNull(now.besideSpatialAudio).generation) }
        }

        assertEquals(generations.size, generations.toSet().size)
        assertTrue(AudioEffectsRuntimeState.current().active)
        assertFalse(checkNotNull(AudioEffectsRuntimeState.current().besideSpatialAudio).active)
    }

    @Test
    fun `remixed channels are only reported while they are heard`() {
        listOf(NeriDspParams.MONO_MIX, NeriDspParams.CHANNEL_SWAP, NeriDspParams.VOCAL_REMOVAL_AMOUNT).forEach { index ->
            val params = neutralDspParams().also { it[index] = 1f }
            assertTrue(publishAndRead(active = true, params))
            assertFalse(publishAndRead(active = false, params))
        }
        assertFalse(publishAndRead(active = true, neutralDspParams()))
    }

    private fun publishAndRead(active: Boolean, params: FloatArray): Boolean {
        val resolution = AudioEffectsResolution(active, params, AudioEffectsInactiveReason.DISABLED.takeUnless { active })
        AudioEffectsRuntimeState.publish(resolution, resolution, usbNativeAllowed = false, route = AudioOutputRoute.WIRED)
        return AudioEffectsRuntimeState.current().remixesChannels
    }

    private fun inactive() = AudioEffectsResolution(
        active = false,
        params = neutralDspParams(),
        inactiveReason = AudioEffectsInactiveReason.DISABLED
    )
}
