package moe.ouom.neriplayer.lanltw.session

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LanTransferProgressGateTest {
    @Test fun queuedOldSourceProgressCannotPoisonTheNextSourcesWireByteCounter() = runTest {
        val gate = LanTransferProgressGate()
        val sent = mutableListOf<Long>()
        var sourceAActive = true
        var lastBytes = -1L
        fun report(bytes: Long) { if (bytes > lastBytes) { lastBytes = bytes; sent += bytes } }
        gate.dispatch(this, { sourceAActive }) { report(8_000_000) }
        sourceAActive = false
        gate.advance()
        lastBytes = -1
        gate.dispatch(this, { true }) { report(1_000) }
        runCurrent()
        assertEquals(listOf(1_000L), sent)
        assertEquals(1_000L, lastBytes)
    }

    @Test fun aChangedPhaseInvalidatesQueuedCallbacksFromLegacyPorts() = runTest {
        val gate = LanTransferProgressGate()
        val sent = mutableListOf<Long>()
        gate.dispatch(this, { true }) { sent += 9_000_000 }
        gate.advance()
        gate.dispatch(this, { true }) { sent += 1_000 }
        runCurrent()
        assertEquals(listOf(1_000L), sent)
    }

    @Test fun cancelledSourceJobsAreRecheckedEvenWhenTheSessionPhaseDidNotChange() = runTest {
        val gate = LanTransferProgressGate()
        val sent = mutableListOf<Long>()
        var active = true
        gate.dispatch(this, { active }) { sent += 9_000_000 }
        active = false
        runCurrent()
        assertEquals(emptyList<Long>(), sent)
    }
}
