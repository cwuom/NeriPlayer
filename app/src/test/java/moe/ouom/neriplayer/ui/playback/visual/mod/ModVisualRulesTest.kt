package moe.ouom.neriplayer.ui.playback.visual.mod

import moe.ouom.neriplayer.mod.manifest.ModBackground
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.playback.visual.mod.ModFrameGuard.Verdict
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ModVisualRulesTest {
    private class Frames(patience: Int) {
        private val guard = ModFrameGuard(patience)
        private var now = 1L

        /** 按固定间隔跑 [seconds] 秒，返回期间出现过的结论 */
        fun run(gapMillis: Double, seconds: Double): Set<Verdict> = buildSet {
            repeat((seconds * 1000 / gapMillis).toInt()) {
                now += (gapMillis * 1_000_000).toLong()
                add(guard.onFrame(now))
            }
        }
    }

    @Test
    fun smoothAnimationIsNeverSlowedDown() {
        for (gap in listOf(1000.0 / 120, 1000.0 / 60, 25.0)) {
            assertEquals(setOf(Verdict.Running, Verdict.Smooth), Frames(patience = 1).run(gap, seconds = 10.0))
        }
    }

    @Test
    fun aShortHitchIsForgiven() {
        val frames = Frames(patience = 1)
        frames.run(16.7, seconds = 2.0)
        val verdicts = frames.run(100.0, seconds = 0.5) + frames.run(16.7, seconds = 6.0)
        assertTrue(verdicts.toString(), Verdict.SlowDown !in verdicts && Verdict.Stop !in verdicts)
    }

    @Test
    fun lastingSlownessFirstHalvesTheRateAndThenStops() {
        val frames = Frames(patience = 2)
        assertEquals(setOf(Verdict.Running, Verdict.SlowDown), frames.run(50.0, seconds = 4.0))
        assertTrue(Verdict.Stop in frames.run(50.0, seconds = 2.0))
        val recovering = Frames(patience = 2)
        recovering.run(50.0, seconds = 2.0)
        assertTrue(Verdict.Smooth in recovering.run(16.7, seconds = 4.0))
        assertEquals("the count starts over", setOf(Verdict.Running, Verdict.SlowDown), recovering.run(50.0, seconds = 3.5) - Verdict.Smooth)
    }

    @Test
    fun backgroundParametersAreKeptWithinSafeLimits() {
        val tuning = ModBackgroundTuning.of(
            ModBackground(speed = 99f, reactivity = -4f, saturation = 5f, brightness = -5f, colors = listOf("#FF0000", "oops", "#00FF00"))
        )
        assertEquals(3f, tuning.speed)
        assertEquals(0f, tuning.reactivity)
        assertEquals(0.6f, tuning.saturate(0.1f), 0.001f)
        assertEquals(-0.4f, tuning.light(0.1f), 0.001f)
        val points = FloatArray(12) { 0.5f }
        assertArrayEquals(
            floatArrayOf(1f, 0f, 0f, 0.5f, 0f, 1f, 0f, 0.5f, 1f, 0f, 0f, 0.5f), tuning.colors(points), 0.001f
        )
    }

    @Test
    fun omittedParametersChangeNothing() {
        assertEquals(ModBackgroundTuning.None, ModBackgroundTuning.of(ModBackground()))
        val points = floatArrayOf(0.1f, 0.2f, 0.3f, 1f)
        assertSame(points, ModBackgroundTuning.None.colors(points))
    }

    @Test
    fun navigationNamesDoNotDependOnRoutes() {
        val named = listOf(Destinations.Home, Destinations.Explore, Destinations.Library, Destinations.Settings).map(::modNavSlot)
        assertEquals(listOf("nav.home", "nav.explore", "nav.library", "nav.settings"), named)
        assertNull(modNavSlot(Destinations.Debug))
    }
}
