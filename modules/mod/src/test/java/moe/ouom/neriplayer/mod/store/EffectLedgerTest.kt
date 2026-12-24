package moe.ouom.neriplayer.mod.store

import java.io.File
import java.io.IOException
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

    private var now = 0L
    private var full = false
    private var writes = 0

    private var trying = emptySet<String>()

    /** 磁盘上那份说谁还在试运行 */
    private fun onDisk(): Set<String> = EffectLedger(file.copyTo(File(folder.root, "copy.json"), overwrite = true)).load()

    private fun reopen() = EffectLedger(file, { now }, { trying = it }) { text ->
        writes++
        if (full) throw IOException("no space left")
        file.writeText(text)
    }.let { it to it.load() }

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
        ledger.pass("a.a/snow/1")
        ledger.begin("a.a/snow/1")
        ledger.begin("a.a/rain/2")
        ledger.end("a.a/rain/2")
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

    /** 通过的那一笔没写成的话，以后别的崩溃也会算到它头上。效果平稳跑着时一直会来报，不能每次都写 */
    @Test
    fun aResultThatCouldNotBeSavedIsSavedLater() {
        val (ledger, _) = reopen()
        ledger.stop("a.a/crashes/1")
        assertTrue(ledger.begin("a.a/snow/1"))
        full = true
        writes = 0
        repeat(20) { ledger.pass("a.a/snow/1") }
        assertEquals("not written again and again while the disk is full", 1, writes)
        assertEquals("still on trial as far as the disk knows", setOf("a.a/snow/1"), onDisk())
        assertTrue("a crash from now on is not its fault", trying.isEmpty())
        full = false
        now += 31_000_000_000L
        assertTrue(ledger.begin("a.a/snow/1"))
        assertEquals("shown again after it passed", emptySet<String>(), onDisk())
        assertTrue(reopen().second.isEmpty())
    }

    /** 旧的那份说它还在试运行，留到下次启动就会被停掉 */
    @Test
    fun aRecordThatIsOutOfDateIsNotLeftBehind() {
        val (ledger, _) = reopen()
        assertTrue(ledger.begin("a.a/snow/1"))
        full = true
        ledger.pass("a.a/snow/1")
        full = false
        assertFalse(file.exists())
        assertTrue(reopen().second.isEmpty())
    }

    /** 一个通过了却写不进去，不能连累还在试运行的另一个：它把应用弄崩时要查得到 */
    @Test
    fun aRecordOthersStillNeedIsKept() {
        val (ledger, _) = reopen()
        assertTrue(ledger.begin("a.a/snow/1") && ledger.begin("a.b/rain/1"))
        full = true
        ledger.pass("a.a/snow/1")
        assertTrue("a.b/rain/1" in onDisk())
        assertEquals(setOf("a.b"), trying)
        ledger.pass("a.b/rain/1")
        assertFalse("nobody needs it any more", file.exists())
    }

    /** 上次没收尾的刚要改记成停掉就写不进去了，旧的那份是唯一的依据 */
    @Test
    fun anInterruptedTrialIsNotLostWhenTheDiskIsFull() {
        reopen().first.begin("a.a/snow/1")
        full = true
        repeat(2) { assertEquals(setOf("a.a/snow/1"), reopen().first.stopped.value) }
        full = false
        assertEquals(setOf("a.a/snow/1"), reopen().first.stopped.value)
    }

    /** 页面重新来过时，新的一处已经在画了，旧的那处才来收尾 */
    @Test
    fun theTrialLastsUntilTheLastPlaceIsDone() {
        val (ledger, _) = reopen()
        repeat(2) { assertTrue(ledger.begin("a.a/snow/1")) }
        ledger.end("a.a/snow/1")
        assertEquals("still drawn somewhere", setOf("a.a") to setOf("a.a/snow/1"), trying to onDisk())
        ledger.end("a.a/snow/1")
        assertEquals(emptySet<String>() to emptySet<String>(), trying to onDisk())
        ledger.end("a.a/snow/1")
        assertTrue(ledger.begin("a.a/snow/1"))
        assertEquals("one too many does not count against the next", setOf("a.a"), trying)
        ledger.end("a.a/snow/1")
        assertTrue(trying.isEmpty())
    }

    @Test
    fun whoIsOnTrialIsToldRightAway() {
        val (ledger, _) = reopen()
        ledger.begin("a.a/snow/1")
        ledger.begin("a.a/rain/1")
        assertEquals(setOf("a.a"), trying)
        ledger.pass("a.a/snow/1")
        assertEquals("the other one is still on trial", setOf("a.a"), trying)
        ledger.stop("a.a/rain/1")
        assertTrue(trying.isEmpty())
        full = true
        assertFalse(ledger.begin("a.b/snow/1"))
        assertTrue("it is not drawn then", trying.isEmpty())
    }

    /** 空间满了的时候，别的效果试运行，不能让以前停掉的又自己跑起来 */
    @Test
    fun whatWasStoppedStaysStoppedWhenTheDiskIsFull() {
        val (ledger, _) = reopen()
        ledger.stop("a.a/crashes/1")
        assertTrue(ledger.begin("a.a/snow/1"))
        full = true
        assertFalse(ledger.begin("a.a/rain/1"))
        ledger.pass("a.a/snow/1")
        full = false
        assertTrue("a.a/crashes/1" in reopen().first.stopped.value)
    }

    @Test
    fun damagedRecordIsTreatedAsEmpty() {
        file.writeText("{broken")
        assertTrue(reopen().second.isEmpty())
    }
}
