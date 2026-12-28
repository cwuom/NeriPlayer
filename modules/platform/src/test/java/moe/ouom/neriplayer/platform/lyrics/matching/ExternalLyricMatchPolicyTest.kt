package moe.ouom.neriplayer.platform.lyrics.matching

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalLyricMatchPolicyTest {

    @Test
    fun durationPolicyAcceptsASlightlyDifferentVersion() {
        assertTrue(
            isExternalLyricDurationCompatible(
                expectedDurationMs = 180_000L,
                candidateDurationMs = 190_000L
            )
        )
    }

    @Test
    fun durationPolicyStillRejectsADifferentArrangement() {
        assertFalse(
            isExternalLyricDurationCompatible(
                expectedDurationMs = 180_000L,
                candidateDurationMs = 205_000L
            )
        )
    }

    @Test
    fun `the lengths may differ by six percent but at least seven and at most fifteen seconds`() {
        assertTrue(isExternalLyricDurationCompatible(100_000L, 107_000L))
        assertFalse(isExternalLyricDurationCompatible(100_000L, 107_001L))
        assertTrue(isExternalLyricDurationCompatible(200_000L, 188_000L))
        assertFalse(isExternalLyricDurationCompatible(200_000L, 187_999L))
        assertTrue(isExternalLyricDurationCompatible(600_000L, 615_000L))
        assertFalse(isExternalLyricDurationCompatible(600_000L, 615_001L))
    }

    @Test
    fun `an unknown length matches nothing`() {
        assertFalse(isExternalLyricDurationCompatible(0L, 5_000L))
        assertFalse(isExternalLyricDurationCompatible(5_000L, 0L))
    }
}
