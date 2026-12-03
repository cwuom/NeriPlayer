package moe.ouom.neriplayer.core.player.lan.timing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LanPrerollTimestampWindowTest {
    @Test fun aCommittedFutureFrameCanAnchorAWindowWithCoherentPastSamples() {
        val window = stableWindow()

        val reference = window.reference(1_450.0)
        assertNotNull(reference)
        assertEquals(24_000L, reference!!.frame)
        assertEquals(1_500.0, reference.elapsedMs, .001)
    }

    @Test fun aWindowWhoseEntirePresentationHistoryIsStillInTheFutureCannotAuthorizePlayback() {
        val window = stableWindow()

        assertNull(window.reference(900.0))
    }

    @Test fun mapsTheLatestInlierFrameThroughTheMedianPhase() {
        val window = LanPrerollTimestampWindow(48_000)
        window.add(stamp(0, 999.0))
        window.add(stamp(6_000, 1_125.0))
        window.add(stamp(12_000, 1_251.0))
        window.add(stamp(18_000, 1_375.0))
        window.add(stamp(24_000, 1_501.0))

        val reference = window.reference(1_501.0)
        assertNotNull(reference)
        assertEquals(24_000L, reference!!.frame)
        assertEquals(1_500.0, reference.elapsedMs, .001)
        assertEquals(3, reference.routeId)
        assertEquals(48_000, reference.sampleRate)
    }

    @Test fun fewerThanFiveSamplesOrLessThanHalfASecondCannotAuthorizePlayback() {
        val tooFew = LanPrerollTimestampWindow(48_000)
        tooFew.add(stamp(0, 1_000.0))
        tooFew.add(stamp(6_000, 1_125.0))
        tooFew.add(stamp(12_000, 1_250.0))
        tooFew.add(stamp(24_000, 1_500.0))
        assertNull(tooFew.reference(1_500.0))

        val shortSpan = LanPrerollTimestampWindow(48_000)
        repeat(5) { shortSpan.add(stamp(it * 4_800L, 1_000.0 + it * 100)) }
        assertNull(shortSpan.reference(1_400.0))
    }

    @Test fun onePublicationOutlierDoesNotEraseAStableWindow() {
        val window = stableWindow()
        window.add(stamp(30_000, 1_725.0))

        val reference = window.reference(1_750.0)
        assertNotNull(reference)
        assertEquals(24_000L, reference!!.frame)
        assertEquals(1_500.0, reference.elapsedMs, .001)
    }

    @Test fun theLatestInlierMustStillBeFreshWhenANewerSampleIsAnOutlier() {
        val window = stableWindow()
        window.add(stamp(30_000, 1_725.0))

        assertNull(window.reference(1_751.0))
    }

    @Test fun aMinorityOfCoherentSamplesCannotHideASustainedPhaseChange() {
        val window = stableWindow()
        window.add(stamp(30_000, 1_725.0))
        window.add(stamp(36_000, 1_850.0))

        assertNull(window.reference(1_850.0))
    }

    @Test fun exactlyEightyPercentOfCoherentSamplesCanProvideAReference() {
        val window = LanPrerollTimestampWindow(48_000)
        repeat(8) { window.add(stamp(it * 3_600L, 1_000.0 + it * 75)) }
        window.add(stamp(28_800, 1_650.0))
        window.add(stamp(32_400, 1_725.0))

        val reference = window.reference(1_750.0)
        assertNotNull(reference)
        assertEquals(25_200L, reference!!.frame)
        assertEquals(1_525.0, reference.elapsedMs, .001)
    }

    @Test fun aSustainedStepMustStabilizeBeforeItCanProduceANewCenter() {
        val window = stableWindow()
        window.add(stamp(48_000, 2_020.0))
        assertNull(window.reference(2_020.0))
        window.add(stamp(54_000, 2_145.0))
        window.add(stamp(60_000, 2_270.0))
        window.add(stamp(66_000, 2_395.0))
        window.add(stamp(72_000, 2_520.0))

        val reference = window.reference(2_520.0)
        assertNotNull(reference)
        assertEquals(72_000L, reference!!.frame)
        assertEquals(2_520.0, reference.elapsedMs, .001)
    }

    @Test fun aWidePhaseDistributionCannotPassTheMedianDeviationLimit() {
        val window = LanPrerollTimestampWindow(48_000)
        window.add(stamp(0, 997.0))
        window.add(stamp(6_000, 1_122.0))
        window.add(stamp(12_000, 1_250.0))
        window.add(stamp(18_000, 1_378.0))
        window.add(stamp(24_000, 1_503.0))

        assertNull(window.reference(1_503.0))
    }

    @Test fun duplicateFramesCannotSatisfyTheMinimumSampleCount() {
        val window = LanPrerollTimestampWindow(48_000)
        window.add(stamp(0, 1_000.0))
        repeat(10) { window.add(stamp(6_000, 1_125.0)) }
        window.add(stamp(12_000, 1_250.0))
        window.add(stamp(24_000, 1_500.0))

        assertNull(window.reference(1_500.0))
    }

    @Test fun samplesOlderThanOneSecondCannotSupportANewReference() {
        val window = stableWindow()
        window.add(stamp(96_000, 3_000.0))

        assertNull(window.reference(3_000.0))
    }

    @Test fun atMostSixtyFourSamplesCanContributeToTheStableSpan() {
        val window = stableWindow()
        repeat(64) { index ->
            window.add(stamp(24_048L + index * 48, 1_501.0 + index))
        }

        assertNull(window.reference(1_564.0))
    }

    @Test fun freshnessAcceptsCommittedFutureFramesButRejectsStalePastFrames() {
        val window = stableWindow()

        assertNotNull(window.reference(1_480.0))
        assertNotNull(window.reference(1_479.0))
        assertNotNull(window.reference(1_750.0))
        assertNull(window.reference(1_751.0))
    }

    private fun stableWindow(): LanPrerollTimestampWindow = LanPrerollTimestampWindow(48_000).also { window ->
        window.add(stamp(0, 1_000.0))
        window.add(stamp(6_000, 1_125.0))
        window.add(stamp(12_000, 1_250.0))
        window.add(stamp(18_000, 1_375.0))
        window.add(stamp(24_000, 1_500.0))
    }

    private fun stamp(frame: Long, elapsedMs: Double) = LanPrerollStamp(frame, elapsedMs, 3, 48_000)
}
