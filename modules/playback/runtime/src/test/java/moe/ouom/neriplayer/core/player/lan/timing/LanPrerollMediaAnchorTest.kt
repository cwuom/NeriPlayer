package moe.ouom.neriplayer.core.player.lan.timing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanPrerollMediaAnchorTest {
    @Test fun differentFirstPcmAnchorsPresentTheSameMediaSampleAtTheSameTime() {
        val requestUs = 1_670_000L
        val sampleUs = 2_000_000L
        val first = checkNotNull(LanPrerollMediaAnchor.create(requestUs, requestUs))
        val second = checkNotNull(LanPrerollMediaAnchor.create(requestUs, 1_706_666))
        val firstStart = checkNotNull(first.atOrigin(5_000.0, 4_000.0))
        val secondStart = checkNotNull(second.atOrigin(5_000.0, 4_000.0))

        assertEquals(5_000.0, firstStart.originMs, 0.0)
        assertEquals(firstStart.originMs, secondStart.originMs, 0.0)
        assertEquals(5_036.666, secondStart.firstMusicMs, .000_001)
        assertEquals(5_330.0, firstStart.firstMusicMs + (sampleUs - first.firstPcmUs) / 1000.0, .000_001)
        assertEquals(5_330.0, secondStart.firstMusicMs + (sampleUs - second.firstPcmUs) / 1000.0, .000_001)
    }

    @Test fun aPositiveMediaGapCannotRescueALateOrInsufficientlyEarlyOrigin() {
        val anchor = checkNotNull(LanPrerollMediaAnchor.create(1_000_000, 2_000_000))

        assertNull(anchor.atOrigin(999.0, 1_000.0))
        assertNull(anchor.atOrigin(1_099.0, 1_000.0))
        assertEquals(2_100.0, checkNotNull(anchor.atOrigin(1_100.0, 1_000.0)).firstMusicMs, 0.0)
    }

    @Test fun clockOffsetAndAbsoluteNudgeMoveBothBoundariesWithoutChangingTheMediaGap() {
        val anchor = checkNotNull(LanPrerollMediaAnchor.create(1_670_000, 1_706_666))
        val start = checkNotNull(anchor.schedule(5_000.0, 120.5, 20, 4_000.0))

        assertEquals(4_859.5, start.originMs, .000_001)
        assertEquals(4_896.166, start.firstMusicMs, .000_001)
        val negativeNudge = checkNotNull(anchor.schedule(5_000.0, -120.5, -20, 4_000.0))
        assertEquals(5_140.5, negativeNudge.originMs, .000_001)
        assertEquals(36.666, negativeNudge.firstMusicMs - negativeNudge.originMs, .000_001)
    }

    @Test fun missingNegativeOrEarlierMediaAnchorsAreRejected() {
        assertNull(LanPrerollMediaAnchor.create(0, null))
        assertNull(LanPrerollMediaAnchor.create(-1, 0))
        assertNull(LanPrerollMediaAnchor.create(1_670_000, 1_669_999))
        assertNull(LanPrerollMediaAnchor.create(0, Long.MIN_VALUE))
    }

    @Test fun invalidClockValuesCannotAuthorizeAMediaStart() {
        val anchor = checkNotNull(LanPrerollMediaAnchor.create(0, 0))

        assertNull(anchor.atOrigin(Double.NaN, 1_000.0))
        assertNull(anchor.atOrigin(2_000.0, Double.POSITIVE_INFINITY))
        assertNull(anchor.schedule(Double.POSITIVE_INFINITY, 0.0, 0, 1_000.0))
        assertNull(anchor.schedule(2_000.0, Double.NaN, 0, 1_000.0))
    }
}
