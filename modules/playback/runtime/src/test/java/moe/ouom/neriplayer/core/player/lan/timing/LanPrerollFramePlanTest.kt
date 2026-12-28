package moe.ouom.neriplayer.core.player.lan.timing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LanPrerollFramePlanTest {
    @Test fun aSubmittedFutureTimestampCanPlaceMusicAfterTheQueuedSilence() {
        val plan = LanPrerollFramePlan(48_000)
        plan.recordSilence(9_600)

        assertTrue(plan.commit(4_800, 1_050.0, 1_300.0, 1_000.0))
        assertEquals(16_800L, plan.firstMusicFrame)
        plan.recordSilence(7_200)
        assertEquals(0, plan.silenceFramesToWrite(960))
        assertEquals(0L, plan.musicPositionUs(350_000))
    }

    @Test fun anUnsubmittedFutureFrameCannotOpenTheMusicBoundary() {
        val plan = LanPrerollFramePlan(48_000)
        plan.recordSilence(2_400)

        assertFalse(plan.commit(4_800, 1_050.0, 1_300.0, 1_000.0))
        assertNull(plan.firstMusicFrame)
    }

    @Test fun silentPrerollDoesNotAdvanceTheMusicTimeline() {
        val plan = LanPrerollFramePlan(48_000)
        plan.recordSilence(48_000)
        plan.recordSilence(12_000)

        assertEquals(60_000L, plan.writtenSilenceFrames)
        assertNull(plan.firstMusicFrame)
        assertEquals(0L, plan.musicPositionUs(1_250_000))
        assertEquals(4_800, plan.silenceFramesToWrite(4_800))
    }

    @Test fun committedDeadlinePreservesTheFirstMusicFrameAndRemovesOnlyTheSilentPrefix() {
        val plan = LanPrerollFramePlan(48_000)
        plan.recordSilence(60_000)

        assertTrue(plan.commit(48_000, 1_000.0, 2_000.0, 1_050.0))
        assertEquals(96_000L, plan.firstMusicFrame)
        assertEquals(60_000L, plan.writtenSilenceFrames)
        assertEquals(0L, plan.musicPositionUs(1_999_999))
        assertEquals(0L, plan.musicPositionUs(2_000_000))
        assertEquals(123_456L, plan.musicPositionUs(2_123_456))
    }

    @Test fun silenceWritesStopExactlyBeforeTheCommittedMusicFrame() {
        val plan = LanPrerollFramePlan(48_000)
        plan.recordSilence(90_000)
        assertTrue(plan.commit(48_000, 1_000.0, 2_000.0, 1_050.0))

        assertEquals(4_800, plan.silenceFramesToWrite(4_800))
        plan.recordSilence(4_800)
        assertEquals(1_200, plan.silenceFramesToWrite(4_800))
        plan.recordSilence(1_200)
        assertEquals(0, plan.silenceFramesToWrite(4_800))
        assertEquals(96_000L, plan.writtenSilenceFrames)
    }

    @Test fun localDeadlineOffsetsMoveTheSilentPrefixWithoutMovingMusicPositionZero() {
        val earlier = LanPrerollFramePlan(48_000)
        val later = LanPrerollFramePlan(48_000)

        assertTrue(earlier.commit(0, 1_000.0, 1_180.0, 1_050.0))
        assertTrue(later.commit(0, 1_000.0, 1_220.0, 1_050.0))
        assertEquals(8_640L, earlier.firstMusicFrame)
        assertEquals(10_560L, later.firstMusicFrame)
        assertEquals(0L, earlier.musicPositionUs(180_000))
        assertEquals(0L, later.musicPositionUs(220_000))
    }

    @Test fun fractionalDeadlinesRoundUpToAvoidPlayingAMusicFrameEarly() {
        val plan = LanPrerollFramePlan(48_000)

        assertTrue(plan.commit(48_000, 1_000.0, 1_000.01, 1_000.0))
        assertEquals(48_001L, plan.firstMusicFrame)
        assertEquals(0L, plan.musicPositionUs(1_000_020))
        assertEquals(1L, plan.musicPositionUs(1_000_021))
    }

    @Test fun lateStaleAndAlreadyQueuedDeadlinesAreRejectedWithoutOpeningThePlan() {
        val late = LanPrerollFramePlan(48_000)
        assertFalse(late.commit(0, 1_000.0, 1_050.0, 1_050.0))
        assertNull(late.firstMusicFrame)

        val stale = LanPrerollFramePlan(48_000)
        assertFalse(stale.commit(0, 1_000.0, 2_000.0, 1_251.0))
        assertNull(stale.firstMusicFrame)

        val unsubmitted = LanPrerollFramePlan(48_000)
        assertFalse(unsubmitted.commit(1, 1_021.0, 2_000.0, 1_000.0))
        assertNull(unsubmitted.firstMusicFrame)

        val overshot = LanPrerollFramePlan(48_000)
        overshot.recordSilence(96_001)
        assertFalse(overshot.commit(48_000, 1_000.0, 2_000.0, 1_050.0))
        assertNull(overshot.firstMusicFrame)
    }

    @Test fun aSecondCommitCannotChangeAnAcceptedMusicBoundary() {
        val plan = LanPrerollFramePlan(48_000)
        assertTrue(plan.commit(48_000, 1_000.0, 2_000.0, 1_050.0))

        assertFalse(plan.commit(48_000, 1_000.0, 2_100.0, 1_050.0))
        assertEquals(96_000L, plan.firstMusicFrame)
        assertEquals(123_456L, plan.musicPositionUs(2_123_456))
    }

    @Test fun invalidFrameAccountingCannotUnderflowOrWritePastMusic() {
        assertThrows(IllegalArgumentException::class.java) { LanPrerollFramePlan(0) }
        assertThrows(IllegalArgumentException::class.java) { LanPrerollFramePlan(-48_000) }
        val plan = LanPrerollFramePlan(48_000)
        assertThrows(IllegalArgumentException::class.java) { plan.recordSilence(-1) }
        assertThrows(IllegalArgumentException::class.java) { plan.silenceFramesToWrite(-1) }
        assertEquals(0L, plan.writtenSilenceFrames)
        assertTrue(plan.commit(0, 1_000.0, 1_100.0, 1_000.0))
        assertThrows(IllegalArgumentException::class.java) { plan.recordSilence(4_801) }
        assertEquals(0L, plan.writtenSilenceFrames)
        plan.recordSilence(4_800)
        assertEquals(0, plan.silenceFramesToWrite(1))
    }

    @Test fun invalidClockValuesFailClosedWithoutChangingTheMusicBoundary() {
        val plan = LanPrerollFramePlan(48_000)
        assertFalse(plan.commit(-1, 1_000.0, 2_000.0, 1_050.0))
        assertFalse(plan.commit(0, Double.NaN, 2_000.0, 1_050.0))
        assertFalse(plan.commit(0, 1_000.0, Double.POSITIVE_INFINITY, 1_050.0))
        assertFalse(plan.commit(0, 1_000.0, 2_000.0, Double.NaN))
        assertNull(plan.firstMusicFrame)
        assertTrue(plan.commit(0, 1_000.0, 2_000.0, 1_050.0))
        assertEquals(48_000L, plan.firstMusicFrame)
    }

    @Test fun aTimestampMayBeAQuarterOfASecondOldAndTheDeadlineMayMeetTheWrittenSilence() {
        val old = LanPrerollFramePlan(48_000)
        assertTrue(old.commit(0, 1_000.0, 2_000.0, 1_250.0))
        val meets = LanPrerollFramePlan(48_000)
        meets.recordSilence(96_000)
        assertTrue(meets.commit(48_000, 1_000.0, 2_000.0, 1_050.0))
        assertEquals(96_000L, meets.firstMusicFrame)
        assertEquals(0, meets.silenceFramesToWrite(960))
    }
    @Test fun musicMayStartWithTheVeryFirstFrame() {
        val plan = LanPrerollFramePlan(48_000)
        assertTrue(plan.commit(0, 1_050.0, 1_050.0, 1_000.0))
        assertEquals(0L, plan.firstMusicFrame)
    }
    @Test fun anEmptyBufferNeedsNoSilence() {
        val plan = LanPrerollFramePlan(48_000)
        plan.recordSilence(0)
        assertEquals(0L, plan.writtenSilenceFrames)
        assertEquals(0, plan.silenceFramesToWrite(0))
    }
}
