package moe.ouom.neriplayer.core.player.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BufferedSeekPolicyTest {
    @Test fun currentAndBufferedEndpointsBelongToTheLoadedInterval() {
        for (target in listOf(120_000L, 350_000L, 600_000L)) {
            for (state in listOf(Player.STATE_READY, Player.STATE_BUFFERING)) {
                assertTrue(canSeekWithinBufferedMedia(target, 120_000L, 600_000L, state, false, true))
            }
        }
    }

    @Test fun targetsOutsideTheActualForwardBufferNeedNormalRecovery() {
        for (target in listOf(-1L, 119_999L, 600_001L)) {
            assertFalse(canSeekWithinBufferedMedia(target, 120_000L, 600_000L, Player.STATE_READY, false, true))
        }
    }

    @Test fun missingEmptyAndStaleBuffersCannotSkipRecovery() {
        assertFalse(canSeekWithinBufferedMedia(0L, 0L, 0L, Player.STATE_READY, false, true))
        assertFalse(canSeekWithinBufferedMedia(0L, 0L, C.TIME_UNSET, Player.STATE_READY, false, true))
        assertFalse(canSeekWithinBufferedMedia(0L, C.TIME_UNSET, 600_000L, Player.STATE_READY, false, true))
        assertFalse(canSeekWithinBufferedMedia(120_000L, 120_000L, 119_999L, Player.STATE_READY, false, true))
        assertFalse(canSeekWithinBufferedMedia(350_000L, 120_000L, 600_000L, Player.STATE_IDLE, false, true))
        assertFalse(canSeekWithinBufferedMedia(350_000L, 120_000L, 600_000L, Player.STATE_ENDED, false, true))
        assertFalse(canSeekWithinBufferedMedia(350_000L, 120_000L, 600_000L, Player.STATE_READY, true, true))
        assertFalse(canSeekWithinBufferedMedia(350_000L, 120_000L, 600_000L, Player.STATE_READY, false, false))
    }
}
