package moe.ouom.neriplayer.core.download.manager.state

import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadedPlaybackRequestStateTest {
    private val state = DownloadedPlaybackRequestState()

    @Test
    fun `request generations increase`() {
        assertEquals(0L, state.latestRequestGeneration())
        assertEquals(1L, state.nextRequestGeneration())
        assertEquals(2L, state.nextRequestGeneration())
        assertEquals(2L, state.latestRequestGeneration())
    }

    @Test
    fun `replacing the job cancels the previous request`() {
        val first = Job()
        assertSame(first, state.replaceJob { first })
        val second = Job()
        assertSame(second, state.replaceJob { second })

        assertTrue(first.isCancelled)
        assertFalse(second.isCancelled)
        second.cancel()
    }

    @Test
    fun `clearing an old job keeps the newer one`() {
        val first = Job()
        state.replaceJob { first }
        val second = Job()
        state.replaceJob { second }

        state.clearJobIfCurrent(first)
        val third = Job()
        state.replaceJob { third }
        assertTrue("the newer job was still registered and got cancelled", second.isCancelled)

        state.clearJobIfCurrent(third)
        val fourth = Job()
        state.replaceJob { fourth }
        assertFalse("a cleared job is not cancelled again", third.isCancelled)
        fourth.cancel()
        third.cancel()
    }
}
