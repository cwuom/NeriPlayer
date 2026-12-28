package moe.ouom.neriplayer.core.player.lan.timing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanPcmNudgeFrameMapTest {
    @Test fun droppingMusicAdvancesOnlyTheLogicalClockAtTheQueuedBoundary() {
        val map = LanPcmNudgeFrameMap(48_000, 48_000, 0)
        assertTrue(map.request(20))
        assertEquals(960, map.framesToDrop(2_000))
        map.recordDrop(52_800, 960)

        assertEquals(99_999L, map.musicPositionUs(1_099_999))
        assertEquals(120_000L, map.musicPositionUs(1_100_000))
        assertEquals(220_000L, map.musicPositionUs(1_200_000))
        assertEquals(960L, map.netFrames)
        assertEquals(0, map.framesToDrop(2_000))
    }

    @Test fun insertedSilenceHoldsTheMusicClockThroughoutTheWholeInterval() {
        val map = LanPcmNudgeFrameMap(48_000, 48_000, 0)
        assertTrue(map.request(-20))
        assertEquals(960, map.framesToInsert(2_000))
        map.recordInsertion(52_800, 960)

        assertEquals(99_999L, map.musicPositionUs(1_099_999))
        assertEquals(100_000L, map.musicPositionUs(1_100_000))
        assertEquals(100_000L, map.musicPositionUs(1_119_999))
        assertEquals(100_000L, map.musicPositionUs(1_120_000))
        assertEquals(110_000L, map.musicPositionUs(1_130_000))
        assertEquals(-960L, map.netFrames)
    }

    @Test fun aDropCanSpanSeveralInputBuffersWithoutAdvancingTheRawCursor() {
        val map = LanPcmNudgeFrameMap(48_000, 48_000, 0)
        map.request(40)
        map.recordDrop(52_800, map.framesToDrop(480))
        assertEquals(1_440, map.framesToDrop(2_000))
        map.recordDrop(52_800, map.framesToDrop(2_000))

        assertEquals(1_920L, map.netFrames)
        assertEquals(140_000L, map.musicPositionUs(1_100_000))
        assertEquals(0, map.framesToDrop(2_000))
    }

    @Test fun rapidResetReversesOnlyFramesAlreadyMaterialized() {
        val map = LanPcmNudgeFrameMap(48_000, 48_000, 0)
        map.request(40)
        map.recordDrop(52_800, 480)
        map.request(0)
        assertEquals(480, map.framesToInsert(2_000))
        map.recordInsertion(52_800, 480)

        assertEquals(0L, map.netFrames)
        assertEquals(110_000L, map.musicPositionUs(1_110_000))
        assertEquals(130_000L, map.musicPositionUs(1_130_000))
        map.request(20)
        map.request(40)
        map.request(0)
        assertEquals(0, map.framesToDrop(2_000))
        assertEquals(0, map.framesToInsert(2_000))
    }

    @Test fun initialNudgeAndRepeatedAbsoluteTargetsNeverAccumulateDelta() {
        val map = LanPcmNudgeFrameMap(48_000, 48_000, -30)
        map.request(20)
        map.recordDrop(52_800, 2_400)
        map.request(20)
        assertEquals(0, map.framesToDrop(5_000))
        map.request(0)
        assertEquals(960, map.framesToInsert(5_000))
        map.recordInsertion(52_800, 960)

        assertEquals(1_440L, map.netFrames)
        assertEquals(150_000L, map.musicPositionUs(1_120_000))
    }

    @Test fun absoluteQuantizationAt44100HzReturnsExactlyToZero() {
        val map = LanPcmNudgeFrameMap(44_100, 0, 0)
        map.request(1)
        map.recordDrop(4_410, map.framesToDrop(1_000))
        map.request(2)
        map.recordDrop(4_410, map.framesToDrop(1_000))
        assertEquals(88L, map.netFrames)
        map.request(0)
        map.recordInsertion(4_410, map.framesToInsert(1_000))

        assertEquals(0L, map.netFrames)
        assertEquals(200_000L, map.musicPositionUs(200_000))
    }

    @Test fun safeHeadPruningBoundsHistoryWithoutChangingRecentMusicTime() {
        val map = LanPcmNudgeFrameMap(48_000, 0, 0)
        repeat(1_000) { index ->
            val raw = (index + 1) * 4_800L
            if (index % 2 == 0) {
                map.request(20)
                map.recordDrop(raw, 960)
            } else {
                map.request(0)
                map.recordInsertion(raw, 960)
            }
        }
        val recent = map.musicPositionUs(100_030_000)
        assertTrue(map.retainedKnots > 1_000)
        map.prune(4_800_000)

        assertTrue(map.retainedKnots <= 40)
        assertEquals(recent, map.musicPositionUs(100_030_000))
    }

    @Test fun theMappedEndStillReachesEveryConsumedFrameAfterDropsAndInsertions() {
        for (value in listOf(-1, 1)) {
            val rate = 44_100
            val prefix = 22_050L
            val musicFrames = 4_001L
            val map = LanPcmNudgeFrameMap(rate, prefix, 0)
            map.request(value)
            if (value > 0) map.recordDrop(prefix + 1_000, 44) else map.recordInsertion(prefix + 1_000, 44)
            val rawEnd = prefix + musicFrames - map.netFrames
            val rawEndUs = rawEnd * 1_000_000 / rate
            val mappedUs = map.musicPositionUs(rawEndUs)
            val consumed = (mappedUs * rate + 999_999) / 1_000_000
            assertEquals(musicFrames, consumed)
        }
    }

    @Test fun invalidAbsoluteTargetsCannotChangeTheLastAcceptedGoal() {
        val map = LanPcmNudgeFrameMap(48_000, 0, 0)
        assertTrue(map.request(20))
        assertFalse(map.request(2_001))
        assertFalse(map.request(-2_001))
        assertEquals(20, map.targetNudgeMs)
        assertEquals(960L, map.targetFrames)
    }

    @Test fun aFractionalPrefixAndInsertionCannotMiscountTheFinalMusicFrame() {
        val map = LanPcmNudgeFrameMap(44_100, 1, 0)
        map.request(-2)
        map.recordInsertion(2, 88)

        val mappedUs = map.musicPositionUs(111L * 1_000_000 / 44_100)
        assertEquals(22L, (mappedUs * 44_100 + 999_999) / 1_000_000)
    }

    @Test fun anOpenedSilenceWriteCanFinishBeforeTheNewestAbsoluteGoalIsApplied() {
        val map = LanPcmNudgeFrameMap(48_000, 0, 0)
        map.request(-20)
        map.recordInsertion(4_800, 240)
        map.request(0)
        map.recordInsertion(5_040, 720)
        map.recordDrop(5_760, map.framesToDrop(2_000))

        assertEquals(0L, map.netFrames)
        assertEquals(120_000L, map.musicPositionUs(120_000))
    }

    @Test fun nudgesReachExactlyTwoSecondsInBothDirections() {
        val map = LanPcmNudgeFrameMap(48_000, 0, 0)
        assertFalse(map.request(2_001))
        assertFalse(map.request(-2_001))
        assertTrue(map.request(2_000))
        assertTrue(map.request(-2_000))
        assertEquals(96_000, map.framesToInsert(Int.MAX_VALUE))
        map.recordInsertion(0, 96_000)
        assertEquals(-96_000L, map.netFrames)
        assertEquals(0, map.framesToInsert(Int.MAX_VALUE))
    }
    @Test fun anEmptyBufferIsAllowedAndChangesNothing() {
        val map = LanPcmNudgeFrameMap(48_000, 0, 0)
        map.request(20)
        assertEquals(0, map.framesToDrop(0))
        assertEquals(0, map.framesToInsert(0))
        map.recordDrop(0, 0)
        map.recordInsertion(0, 0)
        assertEquals(0L, map.netFrames)
    }
}
