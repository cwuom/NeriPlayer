package moe.ouom.neriplayer.core.player.lan.timing

import moe.ouom.neriplayer.core.player.lan.LanMedia3StartPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanRoomOutputTimingTest {
    private val timing = LanRoomOutputTiming()

    @Test fun correctedRoomClockAndNudgeStayOnTheScheduledTimeline() {
        timing.arm(1, LanMedia3StartPlan(1_000, 5_000), 300.0)
        timing.updateClock(304.0, 1_180)
        sample(1_200, 5_198.0)
        assertEquals(6.0, timing.errorMs!!, 0.001)
        sample(1_400, 5_398.0)
        assertEquals(6.0, timing.errorMs!!, 0.001)

        timing.movedByNudge(-30)
        timing.resumeOutput(2, 1_500)
        sample(1_600, 5_574.0, generation = 2)
        assertEquals(0.0, timing.errorMs!!, 0.001)
    }

    @Test fun repeatingTheSameAbsoluteNudgeDoesNotAccumulateCorrection() {
        timing.updateClock(0.0, 900)
        timing.arm(1, LanMedia3StartPlan(1_000, 5_000), 0.0)
        timing.movedByNudge(100)
        timing.resumeOutput(2, 1_100)
        sample(1_200, 5_300.0, generation = 2)
        assertEquals(0.0, timing.errorMs!!, 0.001)

        timing.movedByNudge(100)
        timing.resumeOutput(3, 1_300)
        assertEquals(5_500L, timing.positionForNudge(1_400, 100))
        sample(1_400, 5_500.0, generation = 3)
        assertEquals(0.0, timing.errorMs!!, 0.001)
    }

    @Test fun returningToZeroDropsUnappliedIntermediateNudges() {
        timing.updateClock(0.0, 900)
        timing.arm(1, LanMedia3StartPlan(1_000, 5_000), 0.0)
        timing.movedByNudge(100)
        timing.movedByNudge(200)
        timing.movedByNudge(0)
        timing.resumeOutput(2, 1_300)

        assertEquals(5_400L, timing.positionForNudge(1_400, 0))
        sample(1_400, 5_400.0, generation = 2)
        assertEquals(0.0, timing.errorMs!!, 0.001)
        sample(1_600, 5_600.0, generation = 2)
        assertEquals(0.0, timing.errorMs!!, 0.001)
    }

    @Test fun initialNudgeAlreadyIncludedInThePlanIsNotAppliedTwice() {
        timing.updateClock(304.0, 1_100)
        timing.arm(1, LanMedia3StartPlan(880, 5_000), 300.0, nudgeMs = 120)

        assertEquals(5_324L, timing.positionForNudge(1_200, 120))
        assertEquals(5_354L, timing.positionForNudge(1_200, 150))
        assertEquals(5_204L, timing.positionForNudge(1_200, 0))
        timing.movedByNudge(150)
        timing.resumeOutput(2, 1_150)
        sample(1_200, 5_354.0, generation = 2)
        assertEquals(0.0, timing.errorMs!!, 0.001)
    }

    @Test fun positionBeforeTheFirstClockEstimateUsesTheScheduledOffset() {
        timing.arm(1, LanMedia3StartPlan(1_000, 5_000), 300.0, nudgeMs = -40)

        assertEquals(5_200L, timing.positionForNudge(1_200, -40))
        assertEquals(5_240L, timing.positionForNudge(1_200, 0))
    }

    @Test fun newPlanAndCancellationDiscardThePreviousAbsoluteNudge() {
        timing.updateClock(0.0, 900)
        timing.arm(1, LanMedia3StartPlan(1_000, 5_000), 0.0, nudgeMs = 100)
        timing.movedByNudge(300)
        timing.arm(2, LanMedia3StartPlan(2_000, 8_000), 0.0, nudgeMs = -50)

        assertEquals(8_200L, timing.positionForNudge(2_200, -50))
        sample(2_200, 8_200.0, generation = 2)
        assertEquals(0.0, timing.errorMs!!, 0.001)

        timing.cancel()
        assertNull(timing.positionForNudge(2_400, 300))
        timing.arm(3, LanMedia3StartPlan(3_000, 12_000), 0.0)
        assertEquals(12_200L, timing.positionForNudge(3_200, 0))
        sample(3_200, 12_200.0, generation = 3)
        assertEquals(0.0, timing.errorMs!!, 0.001)
    }

    @Test fun observationsCannotCrossRoutePlanOrClockExpiry() {
        timing.updateClock(0.0, 900)
        timing.arm(1, LanMedia3StartPlan(1_000, 0), 0.0)
        sample(1_100, 90.0)
        assertEquals(10.0, timing.errorMs!!, 0.001)
        sample(1_300, 290.0)
        assertEquals(10.0, timing.errorMs!!, 0.001)
        sample(1_500, 490.0, route = 2)
        assertEquals(10.0, timing.errorMs!!, 0.001)
        timing.observe(2, 1_501)
        assertNull(timing.errorMs)
        sample(12_000, 10_900.0)
        assertNull(timing.errorMs)
        timing.cancel()
        assertNull(timing.hardware.plan)
    }

    @Test fun schedulingBeforeTheFirstClockEstimateDoesNotReportPhaseError() {
        timing.arm(1, LanMedia3StartPlan(100, 0), 0.0)
        sample(200, 90.0)
        assertNull(timing.errorMs)
        sample(400, 290.0)
        assertNull(timing.errorMs)
    }

    @Test fun schedulingWithAnExpiredEstimateWaitsForTheNextProbe() {
        timing.updateClock(10.0, 900)
        timing.arm(1, LanMedia3StartPlan(20_000, 0), 10.0)
        sample(20_100, 90.0)
        assertNull(timing.errorMs)
        sample(20_300, 290.0)
        assertNull(timing.errorMs)
        timing.updateClock(10.0, 20_350)
        sample(20_500, 490.0)
        assertEquals(10.0, timing.errorMs!!, 0.001)
        sample(20_700, 690.0)
        assertEquals(10.0, timing.errorMs!!, 0.001)
    }

    @Test fun estimateReceivedWhilePreparingStillAppliesToTheScheduledPosition() {
        timing.updateClock(14.0, 900)
        timing.arm(1, LanMedia3StartPlan(1_000, 0), 10.0)
        sample(1_100, 100.0)
        assertEquals(4.0, timing.errorMs!!, 0.001)
    }

    @Test fun reconnectingDoesNotReuseThePreviousConnectionClock() {
        timing.updateClock(10.0, 900)
        timing.resetClock()
        timing.arm(2, LanMedia3StartPlan(1_000, 0), 10.0)
        sample(1_100, 90.0, generation = 2)
        assertNull(timing.errorMs)
        sample(1_300, 290.0, generation = 2)
        assertNull(timing.errorMs)
    }

    @Test fun stalePresentationObservationsClearTheReportedPhaseError() {
        timing.updateClock(0.0, 900)
        timing.arm(1, LanMedia3StartPlan(1_000, 0), 0.0)
        sample(1_100, 90.0)
        assertEquals(10.0, timing.errorMs!!, 0.001)

        timing.observe(1, 1_701)
        assertNull(timing.errorMs)
        sample(1_800, 790.0)
        assertEquals(10.0, timing.errorMs!!, 0.001)
        timing.observe(1, 1_779)
        assertNull(timing.errorMs)
    }

    @Test fun aNewRouteReplacesAnObservationAtTheSameTimestamp() {
        timing.updateClock(0.0, 900)
        timing.arm(1, LanMedia3StartPlan(1_000, 0), 0.0)
        sample(1_100, 90.0)
        assertEquals(10.0, timing.errorMs!!, 0.001)

        sample(1_100, 70.0, route = 2)
        assertEquals(30.0, timing.errorMs!!, 0.001)
    }

    private fun sample(elapsed: Long, position: Double, route: Int = 1, generation: Long = 1) {
        timing.hardware.observed(checkNotNull(timing.hardware.plan), LanHardwareObservation(elapsed.toDouble(), position, route))
        timing.observe(generation, elapsed)
    }
}
