package moe.ouom.neriplayer.core.player.karaoke.device

import moe.ouom.neriplayer.core.player.karaoke.KaraokeAutoTuner
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_OVERLAP_PERCENT_MIN
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokePerformanceMode
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeSettings
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KaraokeDeviceProfileTest {
    private val flagship = profile(List(6) { 3_600_000 } + List(2) { 4_600_000 }, memoryMb = 15_500)
    private val midRange = profile(List(4) { 2_000_000 } + List(4) { 2_800_000 }, memoryMb = 7_600)
    private val entry = profile(List(6) { 1_900_000 } + List(2) { 2_300_000 }, memoryMb = 5_600)

    @Test
    fun `stronger devices are offered the larger model and more overlap`() {
        val high = adviseKaraoke(flagship)
        val middle = adviseKaraoke(midRange)
        val low = adviseKaraoke(entry)

        assertEquals(KaraokeModelTier.HIGH, high.recommendedTier)
        assertEquals(KaraokeModelTier.STANDARD, middle.recommendedTier)
        assertTrue(high.balanced.overlapPercent >= middle.balanced.overlapPercent)
        assertTrue(middle.balanced.overlapPercent >= low.balanced.overlapPercent)
        assertTrue(listOf(high, middle, low).all { it.supported })
    }

    @Test
    fun `thread recommendations never exceed the performance cores`() {
        for (device in listOf(flagship, midRange, entry)) {
            val advice = adviseKaraoke(device)
            for (tuning in listOf(advice.efficient, advice.balanced, advice.quality)) {
                assertTrue(tuning.threads in 1..advice.maxThreads)
                assertEquals(tuning, tuning.normalized())
            }
        }
        assertEquals(4, adviseKaraoke(midRange).maxThreads)
    }

    @Test
    fun `devices without a runtime or enough memory are not supported`() {
        assertFalse(adviseKaraoke(flagship.copy(abi = null)).supported)
        assertFalse(adviseKaraoke(entry.copy(totalMemoryMb = 1_900)).supported)
    }

    @Test
    fun `unreadable core frequencies fall back to a conservative profile`() {
        val advice = adviseKaraoke(profile(emptyList(), memoryMb = 8_000))

        assertEquals(4, advice.maxThreads)
        assertEquals(KaraokeModelTier.STANDARD, advice.recommendedTier)
    }

    @Test
    fun `automatic tuning backs off for battery saver and heat`() {
        val advice = adviseKaraoke(flagship)
        val tuner = KaraokeAutoTuner()
        val auto = KaraokeSettings()

        assertEquals(advice.balanced, tuner.resolve(auto, advice, KaraokePowerCondition()))
        assertEquals(advice.efficient, tuner.resolve(auto, advice, KaraokePowerCondition(powerSave = true)))
        assertTrue(tuner.resolve(auto, advice, KaraokePowerCondition(thermalStatus = 2)).cpuBudgetPercent <= 50)
    }

    @Test
    fun `automatic tuning trades overlap for speed only after repeated slow windows`() {
        val advice = adviseKaraoke(midRange)
        val tuner = KaraokeAutoTuner()
        val auto = KaraokeSettings()
        val resolve = { tuner.resolve(auto, advice, KaraokePowerCondition()) }

        assertFalse(tuner.onWindow(audioSeconds = 3.0, computeSeconds = 3.0))
        assertFalse(tuner.onWindow(audioSeconds = 3.0, computeSeconds = 0.5))
        assertFalse(tuner.onWindow(audioSeconds = 3.0, computeSeconds = 3.0))
        assertEquals(advice.balanced, resolve())

        assertTrue(tuner.onWindow(audioSeconds = 3.0, computeSeconds = 3.0))
        assertEquals(advice.balanced.threads + 1, resolve().threads)
        repeat(8) { tuner.onWindow(audioSeconds = 3.0, computeSeconds = 3.0) }
        assertEquals(KARAOKE_OVERLAP_PERCENT_MIN, resolve().overlapPercent)
        assertEquals(advice.maxThreads, resolve().threads)

        tuner.reset()
        assertEquals(advice.balanced, resolve())
    }

    @Test
    fun `manual modes are applied exactly as chosen`() {
        val advice = adviseKaraoke(flagship)
        val tuner = KaraokeAutoTuner()
        repeat(6) { tuner.onWindow(audioSeconds = 1.0, computeSeconds = 2.0) }
        val custom = KaraokeTuning(threads = 1, overlapPercent = 33, lookaheadSeconds = 12, cpuBudgetPercent = 45)
        val settings = KaraokeSettings(performanceMode = KaraokePerformanceMode.CUSTOM, customTuning = custom)

        assertEquals(custom, tuner.resolve(settings, advice, KaraokePowerCondition(powerSave = true)))
        assertEquals(
            advice.quality,
            tuner.resolve(settings.copy(performanceMode = KaraokePerformanceMode.QUALITY), advice, KaraokePowerCondition())
        )
    }

    private fun profile(cores: List<Int>, memoryMb: Int) = KaraokeDeviceProfile(
        coreMaxKhz = cores,
        processors = cores.size.takeIf { it > 0 } ?: 8,
        totalMemoryMb = memoryMb,
        chipset = "test",
        abi = "arm64-v8a"
    )
}
