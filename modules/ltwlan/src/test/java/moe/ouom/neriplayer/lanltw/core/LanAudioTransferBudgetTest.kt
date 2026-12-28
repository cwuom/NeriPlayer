package moe.ouom.neriplayer.lanltw.core

import org.junit.Assert.*
import org.junit.Test

class LanAudioTransferBudgetTest {
    @Test fun onlyNewValidBytesAdvanceTheActivePeersIdleBudget() {
        val budget = LanAudioTransferBudget(0.0, listOf("a", "b"))
        assertFalse(budget.report("a", -1, 100, 1_000.0))
        assertFalse(budget.report("a", 1, -1, 1_000.0))
        assertFalse(budget.report("a", 101, 100, 1_000.0))
        assertFalse(budget.report("other", 1, 100, 1_000.0))
        assertTrue(budget.report("a", 10, 0, 20_000.0))
        assertEquals(30_000.0, budget.deadline(), 0.0)
        budget.ready("b")
        assertEquals(50_000.0, budget.deadline(), 0.0)
        assertFalse(budget.report("a", 10, 100, 40_000.0))
        assertTrue(budget.report("a", 11, 100, 49_000.0))
        assertEquals(79_000.0, budget.deadline(), 0.0)
        assertTrue("the last bytes count too", budget.report("a", 100, 100, 50_000.0))
        assertEquals(80_000.0, budget.deadline(), 0.0)
        budget.ready("a")
        assertEquals(300_000.0, budget.deadline(), 0.0)
    }

    @Test fun lateProgressCannotReviveAnExpiredTransfer() {
        val budget = LanAudioTransferBudget(0.0, listOf("a"))
        assertFalse(budget.report("a", 10, 100, 30_000.0))
        assertEquals(30_000.0, budget.deadline(), 0.0)
    }
}
