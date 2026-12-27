package moe.ouom.neriplayer.core.player.lan.timing

import org.junit.Assert.assertEquals
import org.junit.Test

class LanOutputPhaseLogGateTest {
    private val gate = LanOutputPhaseLogGate()

    /** 播放循环每 200 毫秒问一次，返回实际记下日志的秒数 */
    private fun loggedSeconds(range: IntRange, generation: Long = 1, hasValue: (Double) -> Boolean): List<Double> =
        (range.first * 1000L until range.last * 1000L step 200)
            .filter { gate.due(generation, it, hasValue(it / 1000.0)) }.map { it / 1000.0 }

    @Test fun validValuesAreSampledEveryTenSeconds() {
        assertEquals(listOf(0.0, 10.0, 20.0), loggedSeconds(0..30) { true })
    }

    @Test fun theFirstValueAfterAStartIsCaughtWithinTwoSeconds() {
        assertEquals(listOf(0.0, 2.0, 12.0, 22.0), loggedSeconds(0..30) { it >= 0.4 })
    }

    @Test fun aDeviceThatNeverReportsAValueCannotFloodTheLog() {
        assertEquals(listOf(0.0, 2.0, 4.0, 6.0, 8.0, 10.0, 20.0, 30.0), loggedSeconds(0..40) { false })
    }

    @Test fun valuesLostLaterAreRetriedQuicklyAgain() {
        assertEquals(listOf(0.0, 10.0, 12.0, 22.0), loggedSeconds(0..30) { it < 10 || it >= 11 })
    }

    @Test fun aNewStartIsLoggedAtOnce() {
        loggedSeconds(0..15) { false }
        assertEquals(listOf(15.0, 17.0, 19.0), loggedSeconds(15..20, generation = 2) { false })
    }
}
