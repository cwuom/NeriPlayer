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
    private val flagship = profile(List(6) { 3_600_000 } + List(2) { 4_600_000 }, memoryMb = 15_500).copy(matrixUnit = true)
    private val flagshipWithoutMatrixUnit = profile(List(4) { 2_200_000 } + List(3) { 3_000_000 } + 3_400_000, memoryMb = 15_500)
    private val midRange = profile(List(4) { 2_000_000 } + List(4) { 2_800_000 }, memoryMb = 7_600)
    private val entry = profile(List(6) { 1_900_000 } + List(2) { 2_300_000 }, memoryMb = 5_600)

    @Test
    fun `stronger devices are offered the larger model and more overlap`() {
        val high = adviseKaraoke(flagship)
        val middle = adviseKaraoke(midRange)
        val low = adviseKaraoke(entry)

        assertEquals(KaraokeModelTier.ULTRA, high.recommendedTier)
        assertEquals(KaraokeModelTier.STANDARD, middle.recommendedTier)
        assertTrue(high.balanced.overlapPercent >= middle.balanced.overlapPercent)
        assertTrue(middle.balanced.overlapPercent >= low.balanced.overlapPercent)
        assertTrue(listOf(high, middle, low).all { it.supported })
    }

    @Test
    fun `fast devices without a matrix unit get more threads and the standard model`() {
        val advice = adviseKaraoke(flagshipWithoutMatrixUnit)

        assertEquals(1, adviseKaraoke(flagship).balanced.threads)
        assertEquals(2, advice.balanced.threads)
        assertEquals(100, advice.balanced.cpuBudgetPercent)
        assertEquals(KaraokeModelTier.STANDARD, advice.recommendedTier)
    }

    @Test
    fun `the matrix unit is read from the feature list of the processor`() {
        assertTrue(hasMatrixUnit("processor\t: 0\nFeatures\t: fp asimd i8mm sme smei8i32\nCPU part\t: 0x002"))
        assertFalse(hasMatrixUnit("processor\t: 0\nFeatures\t: fp asimd i8mm sve2\nHardware\t: sme"))
        assertFalse(hasMatrixUnit("Features\t: fp asimd smei8i32"))
        assertFalse(hasMatrixUnit(""))
    }

    @Test
    fun `thread recommendations never exceed the performance cores`() {
        for (device in listOf(flagship, flagshipWithoutMatrixUnit, midRange, entry)) {
            val advice = adviseKaraoke(device)
            for (tuning in listOf(advice.efficient, advice.balanced, advice.quality)) {
                assertTrue(tuning.threads in 1..advice.maxThreads)
                assertEquals(tuning, tuning.normalized())
            }
        }
        assertEquals(4, adviseKaraoke(midRange).maxThreads)
    }

    @Test
    fun `adjacent amounts of reserved device memory keep the same recommendation`() {
        val fast = profile(List(4) { 3_200_000 } + List(4) { 1_700_000 }, memoryMb = 10_499).copy(matrixUnit = true)
        val before = adviseKaraoke(fast).recommendedTier
        val after = adviseKaraoke(fast.copy(totalMemoryMb = 10_500)).recommendedTier
        assertEquals(before, after)
        assertEquals(KaraokeModelTier.ULTRA, fast.recommendedTier(ultraMemoryMb = 200))
        assertEquals(KaraokeModelTier.STANDARD, fast.recommendedTier(ultraMemoryMb = 900))
        assertEquals(KaraokeModelTier.STANDARD, fast.copy(matrixUnit = false).recommendedTier(ultraMemoryMb = 200))
        assertEquals(KaraokeModelTier.ULTRA, adviseKaraoke(fast.copy(totalMemoryMb = 12_288)).recommendedTier)
    }

    @Test
    fun `unknown clocks start conservatively and thread counts respect actual processors`() {
        val unknown = profile(emptyList(), memoryMb = 12_288).copy(matrixUnit = true)
        val advice = adviseKaraoke(unknown)
        assertEquals(2, advice.balanced.threads)
        assertEquals(4, advice.maxThreads)
        assertEquals(KaraokeModelTier.STANDARD, advice.recommendedTier)
        assertEquals(2, adviseKaraoke(midRange.copy(processors = 2)).maxThreads)
        assertEquals(1, adviseKaraoke(midRange.copy(processors = 0)).maxThreads)
    }

    @Test
    fun `matrix instructions must be present on each reported feature line`() {
        assertFalse(hasMatrixUnit("Features: fp asimd sme\nFeatures: fp asimd"))
        assertTrue(hasMatrixUnit("  Features : fp sme\nFeatures\t: asimd sme"))
        assertFalse(hasMatrixUnit("Features available: sme"))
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
    fun `severe heat lowers chosen parameters but never raises them`() {
        val advice = adviseKaraoke(midRange)
        val tuner = KaraokeAutoTuner()
        val severe = KaraokePowerCondition(thermalStatus = 3)
        val quality = KaraokeSettings(performanceMode = KaraokePerformanceMode.QUALITY)
        assertEquals(advice.quality, tuner.resolve(quality, advice, KaraokePowerCondition(thermalStatus = 2)))
        assertFalse(tuner.powerLimited)
        assertEquals(advice.efficient.copy(cpuBudgetPercent = 50), tuner.resolve(quality, advice, severe))
        assertTrue(tuner.powerLimited)

        val light = advice.quality.copy(threads = 1, lookaheadSeconds = 10)
        val custom = KaraokeSettings(performanceMode = KaraokePerformanceMode.CUSTOM, customTuning = light)
        val limited = tuner.resolve(custom, advice, severe)
        assertEquals(1, limited.threads)
        assertEquals(10, limited.lookaheadSeconds)
        assertEquals(advice.efficient.overlapPercent, limited.overlapPercent)
    }

    @Test
    fun `a persistent one and a half times speed cannot cancel heat or battery limits`() {
        val advice = adviseKaraoke(profile(List(4) { 2_800_000 } + List(4) { 1_800_000 }, 8_192))
        for (power in listOf(KaraokePowerCondition(false, 2), KaraokePowerCondition(true, 0), KaraokePowerCondition(true, 2))) {
            val tuner = KaraokeAutoTuner()
            val auto = KaraokeSettings()
            val limited = tuner.resolve(auto, advice, power)
            assertEquals(2, limited.threads)
            assertEquals(if (power.warm) 50 else 70, limited.cpuBudgetPercent)
            repeat(10) {
                tuner.onWindow(3.0, 2.0)
                assertEquals("window ${it + 1}", limited, tuner.resolve(auto, advice, power))
            }
            assertFalse(tuner.exhausted)
            assertEquals(advice.balanced, tuner.resolve(auto, advice, KaraokePowerCondition()))
        }
    }

    @Test
    fun `heating up clears earlier acceleration and discards slow samples until cool`() {
        val advice = adviseKaraoke(midRange)
        val tuner = KaraokeAutoTuner()
        val auto = KaraokeSettings()
        repeat(2) { tuner.onWindow(2.0, 3.0) }
        assertTrue(tuner.resolve(auto, advice, KaraokePowerCondition()).threads > advice.balanced.threads)
        assertEquals(advice.balanced, tuner.resolve(auto, advice, KaraokePowerCondition(thermalStatus = 1)))
        repeat(8) { assertFalse(tuner.onWindow(2.0, 3.0)) }
        assertEquals(advice.balanced, tuner.resolve(auto, advice, KaraokePowerCondition()))
        assertFalse(tuner.onWindow(2.0, 3.0))
        assertTrue(tuner.onWindow(2.0, 3.0))
    }

    @Test
    fun `buffered playback avoids unnecessary boosts and recovers after sustained headroom`() {
        val advice = adviseKaraoke(midRange)
        val tuner = KaraokeAutoTuner()
        fun tuning() = tuner.resolve(KaraokeSettings(), advice, KaraokePowerCondition())
        repeat(6) { assertFalse(tuner.onWindow(3.0, 2.0, bufferedSeconds = 9f)) }
        assertEquals(advice.balanced, tuning())
        assertFalse(tuner.onWindow(3.0, 2.0, bufferedSeconds = 0.5f))
        assertTrue(tuner.onWindow(3.0, 2.0, bufferedSeconds = 0.5f))
        assertTrue(tuning().threads > advice.balanced.threads)
        repeat(3) { assertFalse(tuner.onWindow(3.0, 1.0, bufferedSeconds = 9f)) }
        assertTrue(tuner.onWindow(3.0, 1.0, bufferedSeconds = 9f))
        assertEquals(advice.balanced, tuning())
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
        assertFalse(tuner.exhausted)
        val reactions = (1..8).count { tuner.onWindow(audioSeconds = 3.0, computeSeconds = 3.0) }
        assertEquals(KARAOKE_OVERLAP_PERCENT_MIN, resolve().overlapPercent)
        assertEquals(advice.maxThreads, resolve().threads)
        // 再降一次重叠，再报告一次彻底跟不上，之后不再反复通知
        assertEquals(2, reactions)
        assertTrue(tuner.exhausted)

        tuner.reset()
        assertEquals(advice.balanced, resolve())
        assertFalse(tuner.exhausted)
    }

    @Test
    fun `a model is loaded only with memory to spare`() {
        assertTrue(hasRoomForModel(modelMb = 0, freeMb = 0))
        assertTrue(hasRoomForModel(modelMb = 330, freeMb = 600))
        assertFalse(hasRoomForModel(modelMb = 330, freeMb = 500))
        assertFalse(hasRoomForModel(modelMb = 100, freeMb = 0))
    }

    @Test
    fun `a model that takes too much of the total memory is marked`() {
        assertTrue(modelFitsDevice(modelMb = 330, totalMemoryMb = 11_200))
        assertFalse(modelFitsDevice(modelMb = 330, totalMemoryMb = 5_600))
        assertTrue(modelFitsDevice(modelMb = 0, totalMemoryMb = 0))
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
