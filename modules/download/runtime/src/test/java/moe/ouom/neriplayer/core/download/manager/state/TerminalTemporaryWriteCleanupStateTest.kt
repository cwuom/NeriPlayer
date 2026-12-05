package moe.ouom.neriplayer.core.download.manager.state

import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalTemporaryWriteCleanupStateTest {
    private val state = TerminalTemporaryWriteCleanupState()

    @Test
    fun `enqueue launches one cleanup job while it is active`() = runTest {
        val job = Job()
        var launches = 0
        state.enqueue(listOf("a", " ", "b")) { launches += 1; job }
        state.enqueue(listOf("c")) { launches += 1; Job() }

        assertEquals(1, launches)
        assertSame(job, state.currentJob)
        assertFalse(state.mutex.isLocked)
        job.cancel()
    }

    @Test
    fun `take pending consumes targets and the wake request`() = runTest {
        state.enqueue(listOf("a", "b")) { Job() }

        assertEquals(listOf("a", "b") to true, state.takePending())
        assertEquals(emptyList<String>() to false, state.takePending())
    }

    @Test
    fun `wake without targets still requests cleanup`() = runTest {
        state.enqueue(emptyList()) { Job() }
        assertEquals(emptyList<String>() to true, state.takePending())
    }

    @Test
    fun `retire keeps the job while work is pending`() = runTest {
        val job = Job()
        state.enqueue(listOf("a")) { job }
        assertTrue("pending targets keep the job", state.retireIfIdle())
        assertSame(job, state.currentJob)

        state.takePending()
        assertFalse(state.retireIfIdle())
        assertNull(state.currentJob)
        job.cancel()
    }

    @Test
    fun `a finished job is replaced on the next enqueue`() = runTest {
        val finished = Job().apply { complete() }
        state.enqueue(listOf("a")) { finished }
        val next = Job()
        state.enqueue(listOf("b")) { next }
        assertSame(next, state.currentJob)
        next.cancel()
    }
}
