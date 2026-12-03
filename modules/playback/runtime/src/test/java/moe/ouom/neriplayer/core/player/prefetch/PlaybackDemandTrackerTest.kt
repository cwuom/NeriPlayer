package moe.ouom.neriplayer.core.player.prefetch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackDemandTrackerTest {
    private val tracker = PlaybackDemandTracker()

    @Test
    fun `replacing the key moves the playback demand to the new key`() {
        tracker.replace("first", "start")
        assertEquals("first", tracker.currentCacheKey)
        assertTrue(tracker.shouldYieldPrefetch("first"))

        tracker.replace("second", "resolved")

        assertEquals("second", tracker.currentCacheKey)
        assertFalse("previous demand is released", tracker.shouldYieldPrefetch("first"))
        assertTrue(tracker.shouldYieldPrefetch("second"))
    }

    @Test
    fun `replacing with the same key keeps the demand`() {
        tracker.replace("same", "start")
        tracker.replace("same", "again")

        assertEquals("same", tracker.currentCacheKey)
        assertTrue(tracker.shouldYieldPrefetch("same"))
    }

    @Test
    fun `null or blank keys are tracked without marking demand`() {
        tracker.replace("first", "start")
        tracker.replace(null, "local")

        assertNull(tracker.currentCacheKey)
        assertFalse(tracker.shouldYieldPrefetch("first"))

        tracker.replace(" ", "blank")

        assertEquals(" ", tracker.currentCacheKey)
        assertFalse(tracker.shouldYieldPrefetch(" "))
    }

    @Test
    fun `clear releases the current key and ignores an empty tracker`() {
        tracker.clear("nothing")
        assertNull(tracker.currentCacheKey)

        tracker.replace("key", "start")
        tracker.clear("stop")

        assertNull(tracker.currentCacheKey)
        assertFalse(tracker.shouldYieldPrefetch("key"))
    }
}
