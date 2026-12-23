package moe.ouom.neriplayer.mod.store

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EffectLedgerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var file: File

    @Before
    fun setUp() {
        file = File(folder.root, "effects.json")
    }

    private fun reopen() = EffectLedger(file).let { it to it.load() }

    @Test
    fun effectOnTrialWhenTheAppDiedIsStoppedNextTime() {
        val (ledger, _) = reopen()
        ledger.begin("a.a/snow/1")
        val (next, interrupted) = reopen()
        assertEquals(setOf("a.a/snow/1"), interrupted)
        assertEquals(setOf("a.a/snow/1"), next.stopped.value)
        val (third, again) = reopen()
        assertTrue("the same crash is reported once", again.isEmpty())
        assertEquals(setOf("a.a/snow/1"), third.stopped.value)
    }

    @Test
    fun passedOrAbandonedTrialsLeaveNoSuspicion() {
        val (ledger, _) = reopen()
        ledger.begin("a.a/snow/1")
        ledger.finish("a.a/snow/1", passed = true)
        ledger.begin("a.a/snow/1")
        ledger.begin("a.a/rain/2")
        ledger.finish("a.a/rain/2", passed = false)
        val (next, interrupted) = reopen()
        assertTrue(interrupted.isEmpty())
        assertTrue(next.stopped.value.isEmpty())
    }

    @Test
    fun forgettingGivesOnlyThatModAnotherChance() {
        val (ledger, _) = reopen()
        ledger.stop("a.a/snow/1")
        ledger.stop("a.ab/snow/1")
        ledger.forget("a.a")
        assertEquals(setOf("a.ab/snow/1"), ledger.stopped.value)
        assertEquals(setOf("a.ab/snow/1"), reopen().first.stopped.value)
    }

    @Test
    fun trialThatCannotBeRecordedDoesNotStart() {
        val (ledger, _) = reopen()
        assertTrue(ledger.begin("a.a/snow/1"))
        file.delete()
        assertTrue(File(file, "blocked").mkdirs())
        assertFalse(ledger.begin("a.a/rain/1"))
        assertFalse("a second attempt is not waved through", ledger.begin("a.a/rain/1"))
    }

    @Test
    fun damagedRecordIsTreatedAsEmpty() {
        file.writeText("{broken")
        assertTrue(reopen().second.isEmpty())
    }
}
