package moe.ouom.neriplayer.core.download.manager.state

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadCancellationStateTest {
    @Test
    fun `cancelled songs are marked and unmarked singly or in bulk`() {
        val state = DownloadCancellationState()

        assertTrue(state.markCancelled("a"))
        assertFalse(state.markCancelled("a"))
        state.markCancelled("b")
        assertTrue(state.isCancelled("a"))

        assertTrue(state.unmarkCancelled("a"))
        assertFalse(state.isCancelled("a"))
        assertTrue(state.unmarkCancelled(listOf("b", "c")))
        assertFalse(state.isCancelled("b"))
    }

    @Test
    fun `operation ids are put, merged and removed`() {
        val state = DownloadCancellationState()
        assertNull(state.operationIds("a"))

        state.mergeOperationIds("a", setOf("op1"))
        state.mergeOperationIds("a", setOf("op2"))
        assertEquals(setOf("op1", "op2"), state.operationIds("a"))

        assertEquals(setOf("op1", "op2"), state.putOperationIds("a", setOf("op3")))
        assertEquals(setOf("op3"), state.removeOperationIds("a"))
        assertNull(state.operationIds("a"))
    }

    @Test
    fun `cleanup activity is tracked per song`() {
        val state = DownloadCancellationState()

        assertTrue(state.markCleanupActive(listOf("a", "b")))
        assertFalse(state.markCleanupActive("a"))
        assertTrue(state.isCleanupActive("b"))
        assertTrue(state.clearCleanupActive("b"))
        assertFalse(state.isCleanupActive("b"))
    }

    @Test
    fun `snapshot jobs keep the first registration and only remove the matching job`() {
        val state = DownloadCancellationState()
        val first = CompletableDeferred<Set<String>>()
        val second = CompletableDeferred<Set<String>>()

        assertNull(state.putSnapshotJobIfAbsent("a", first))
        assertSame(first, state.putSnapshotJobIfAbsent("a", second))
        assertSame(first, state.snapshotJob("a"))
        assertTrue(state.hasSnapshotJob("a"))

        assertFalse(state.removeSnapshotJob("a", second))
        assertTrue(state.removeSnapshotJob("a", first))
        assertFalse(state.hasSnapshotJob("a"))

        state.putSnapshotJobIfAbsent("a", second)
        assertSame(second, state.removeSnapshotJob("a"))
        assertNull(state.snapshotJob("a"))
    }

    @Test
    fun `snapshot cutoffs keep the earliest boundary`() {
        val state = DownloadCancellationState()

        assertNull(state.putSnapshotCutoffIfAbsent("a", 10L))
        assertEquals(10L, state.putSnapshotCutoffIfAbsent("a", 20L))
        assertEquals(10L, state.snapshotCutoff("a"))
        assertTrue(state.hasSnapshotCutoff("a"))
        assertEquals(10L, state.removeSnapshotCutoff("a"))
        assertFalse(state.hasSnapshotCutoff("a"))
    }

    @Test
    fun `snapshot resolution and force new flags are tracked per song`() {
        val state = DownloadCancellationState()

        assertTrue(state.markSnapshotResolved("a"))
        assertTrue(state.isSnapshotResolved("a"))
        assertTrue(state.clearSnapshotResolved("a"))
        assertFalse(state.isSnapshotResolved("a"))

        assertTrue(state.markForceNew("a"))
        assertTrue(state.requiresForceNew("a"))
        assertTrue(state.clearForceNew("a"))
        assertFalse(state.requiresForceNew("a"))
    }

    @Test
    fun `identical active convergence is reused and the new job is cancelled`() {
        val state = DownloadCancellationState()
        val running = Job()
        val duplicate = Job()

        assertTrue(state.installConvergence("a", 1L, setOf("op"), running))
        assertTrue(state.hasConvergence("a"))
        assertFalse(state.installConvergence("a", 1L, setOf("op"), duplicate))
        assertTrue(duplicate.isCancelled)
        assertFalse(running.isCancelled)
        running.cancel()
    }

    @Test
    fun `changed convergence replaces and cancels the previous job`() {
        val state = DownloadCancellationState()
        val previous = Job()
        val replacement = Job()

        state.installConvergence("a", 1L, setOf("op"), previous)
        assertTrue(state.installConvergence("a", 2L, setOf("op"), replacement))
        assertTrue(previous.isCancelled)

        state.releaseConvergence("a", previous)
        assertTrue(state.hasConvergence("a"))
        state.releaseConvergence("a", replacement)
        assertFalse(state.hasConvergence("a"))
        replacement.cancel()
    }

    @Test
    fun `different operation ids replace convergence within the same generation`() {
        val state = DownloadCancellationState()
        val previous = Job()
        val replacement = Job()

        assertTrue(state.installConvergence("a", 1L, setOf("op1"), previous))
        assertTrue(state.installConvergence("a", 1L, setOf("op2"), replacement))

        assertTrue(previous.isCancelled)
        assertFalse(replacement.isCancelled)
        state.releaseConvergence("a", previous)
        assertTrue(state.hasConvergence("a"))
        state.releaseConvergence("a", replacement)
        assertFalse(state.hasConvergence("a"))
        replacement.cancel()
    }

    @Test
    fun `finished convergence with the same identity is replaced`() {
        val state = DownloadCancellationState()
        val finished = Job().apply { cancel() }
        val replacement = Job()

        state.installConvergence("a", null, emptySet(), finished)
        assertTrue(state.installConvergence("a", null, emptySet(), replacement))
        assertFalse(replacement.isCancelled)
        replacement.cancel()
    }
}
