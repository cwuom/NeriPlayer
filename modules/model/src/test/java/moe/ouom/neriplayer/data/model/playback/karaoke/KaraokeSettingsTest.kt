package moe.ouom.neriplayer.data.model.playback.karaoke

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KaraokeSettingsTest {
    @Test
    fun `stored settings survive a round trip`() {
        val settings = KaraokeSettings(
            vocalLevel = 0.35f,
            accompanimentLevel = 1.2f,
            performanceMode = KaraokePerformanceMode.CUSTOM,
            customTuning = KaraokeTuning(threads = 3, overlapPercent = 20, lookaheadSeconds = 12, cpuBudgetPercent = 60),
            preferredModelId = "m"
        )

        assertEquals(settings, KaraokeSettingsCodec.decode(KaraokeSettingsCodec.encode(settings)))
    }

    @Test
    fun `damaged or unknown content falls back to defaults`() {
        assertEquals(KaraokeSettings(), KaraokeSettingsCodec.decode(null))
        assertEquals(KaraokeSettings(), KaraokeSettingsCodec.decode("{broken"))
        assertEquals(
            KaraokeSettings(vocalLevel = 0.5f),
            KaraokeSettingsCodec.decode("""{"vocalLevel":0.5,"performanceMode":"FUTURE","extra":1}""")
        )
    }

    @Test
    fun `the processor choice is kept and an unknown one falls back to automatic`() {
        for (compute in KaraokeCompute.entries) {
            assertEquals(compute, KaraokeSettingsCodec.decode(KaraokeSettingsCodec.encode(KaraokeSettings(compute = compute))).compute)
        }
        assertEquals(KaraokeCompute.AUTO, KaraokeSettingsCodec.decode("""{"compute":"FUTURE"}""").compute)
        assertEquals(KaraokeCompute.AUTO, KaraokeSettingsCodec.decode("""{"vocalLevel":0.5}""").compute)
    }

    @Test
    fun `out of range values are brought back into range`() {
        val settings = KaraokeSettingsCodec.decode(
            """{"vocalLevel":9,"accompanimentLevel":-1,"customTuning":{"threads":99,"overlapPercent":90,"cpuBudgetPercent":0}}"""
        )

        assertEquals(KARAOKE_LEVEL_MAX, settings.vocalLevel, 0f)
        assertEquals(KARAOKE_LEVEL_MIN, settings.accompanimentLevel, 0f)
        assertEquals(KARAOKE_THREADS_MAX, settings.customTuning.threads)
        assertEquals(KARAOKE_OVERLAP_PERCENT_MAX, settings.customTuning.overlapPercent)
        assertEquals(KARAOKE_CPU_BUDGET_PERCENT_MIN, settings.customTuning.cpuBudgetPercent)
        assertEquals(KARAOKE_LEVEL_MIN, KaraokeSettings(vocalLevel = Float.NaN).normalized().vocalLevel, 0f)
    }

    @Test
    fun `presets only replace the two levels`() {
        val settings = KaraokeSettings(preferredModelId = "m")

        KaraokeMixPreset.entries.forEach { preset ->
            val applied = preset.applyTo(settings)
            assertTrue(preset.matches(applied))
            assertEquals("m", applied.preferredModelId)
            assertFalse(applied.isOriginalMix)
        }
    }
}
