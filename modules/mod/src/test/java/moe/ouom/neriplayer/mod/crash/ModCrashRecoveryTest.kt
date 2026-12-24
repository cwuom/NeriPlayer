package moe.ouom.neriplayer.mod.crash

import java.io.File
import java.io.IOException
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModHalt
import moe.ouom.neriplayer.mod.store.ModStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModCrashRecoveryTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val store by lazy { ModStore(folder.root) }
    private val files by lazy { ModCrashFiles(folder.root) }
    private val recovery by lazy { ModCrashRecovery(folder.root) }
    private val mod = InstalledMod(ModManifestParser.parse(ModTestHarness.neri("")), "abc", enabled = true)
    private val other = mod.copy(manifest = mod.manifest.copy(id = "com.example.other", name = "另一个"))

    @Before
    fun install() = store.saveAll(listOf(mod, other))

    private fun found(id: String) = store.readAll().first { it.id == id }

    private fun kotlinCrash(name: String = "crash.log") = ModCrashReport(name, ModCrashKind.Kotlin, "Thread: main")

    private fun shown(vararg modIds: String) = ModCrashClues(mapOf(ModWork.View to modIds.toSet()), onMain = true, message = "IllegalStateException: boom")

    @Test
    fun theModBehindTheCrashIsTurnedOffAndTheRestStays() {
        files.clues = shown(mod.id, other.id).copy(thrownBy = other.id)
        assertEquals("the app can start normally", ModCrashOutcome.Settled, recovery.settle(kotlinCrash()))
        val halted = found(other.id)
        assertEquals(ModHalt.Crashed, halted.halt)
        assertEquals("IllegalStateException: boom", halted.haltMessage)
        assertTrue("the user is told about it", halted.haltNews)
        assertFalse(halted.switchedOn)
        assertTrue(found(mod.id).switchedOn)
        assertNull(files.clues)
    }

    /** 停用以后、清掉报告之前应用又没了。同一份报告再来时已经处理好了，不用进安全模式 */
    @Test
    fun aReportThatWasNotClearedInTimeIsStillSettled() {
        files.clues = shown(mod.id, other.id).copy(thrownBy = mod.id)
        repeat(3) { assertEquals(ModCrashOutcome.Settled, recovery.settle(kotlinCrash())) }
        assertTrue(found(other.id).switchedOn)
        store.saveAll(store.readAll().map { it.copy(enabled = true, halt = null) })
        assertEquals("the user turned it on again", ModCrashOutcome.Open, recovery.settle(kotlinCrash()))
        assertEquals(ModCrashOutcome.None, recovery.settle(null))
        assertNull("nothing is left once the report is gone", files.suspects)
    }

    /** 每一次照常启动都至少少了一个开着的模组，所以怎么也绕不成圈 */
    @Test
    fun crashingAgainWithoutARunningModOpensSafeMode() {
        val clues = shown(mod.id).copy(thrownBy = mod.id)
        files.clues = clues
        assertEquals(ModCrashOutcome.Settled, recovery.settle(kotlinCrash("1.log")))
        files.clues = clues
        repeat(2) { assertEquals(ModCrashOutcome.Open, recovery.settle(kotlinCrash("2.log"))) }
    }

    /** 存储空间满了写不出报告，只有系统记着应用是崩溃退出的 */
    @Test
    fun aNativeCrashWithoutAReportIsNoticedToo() {
        val before = System.currentTimeMillis() - 60_000
        files.clues = ModCrashClues(mapOf(ModWork.Sound to setOf(mod.id)))
        assertEquals("the crash was before this run", ModCrashOutcome.None, recovery.settle(null) { since -> before >= since })
        assertNull(files.clues)

        files.clues = ModCrashClues(mapOf(ModWork.Sound to setOf(mod.id)))
        val now = System.currentTimeMillis() + 60_000
        repeat(2) { assertEquals("asked until the user decides", ModCrashOutcome.Open, recovery.settle(null) { since -> now >= since }) }
        assertEquals(listOf(mod.manifest.name), recovery.suspects(""))
        assertTrue(found(mod.id).switchedOn)

        recovery.forgetSuspects()
        files.clues = null
        assertEquals("a later problem is another matter", emptyList<String>(), recovery.suspects(""))
        assertEquals("nothing was in use, so nobody is asked", ModCrashOutcome.None, recovery.settle(null) { true })
    }

    @Test
    fun suspectsAreNamedAndOnlyTheUserDecides() {
        files.clues = shown(mod.id, other.id)
        assertEquals(ModCrashOutcome.Open, recovery.settle(kotlinCrash()))
        assertTrue(found(mod.id).switchedOn && found(other.id).switchedOn)
        assertEquals(listOf(mod.manifest.name, "另一个"), recovery.suspects("crash.log"))
        assertEquals("another crash has nothing to do with them", emptyList<String>(), recovery.suspects("earlier.log"))
        assertEquals("opening safe mode again asks nothing new", ModCrashOutcome.Open, recovery.settle(kotlinCrash()))

        assertEquals(2, recovery.disableSuspects())
        assertEquals(listOf(false, false), store.readAll().map(InstalledMod::enabled))
        assertNull("the user did it, nothing to tell", found(mod.id).halt)
        assertEquals(emptyList<String>(), recovery.suspects("crash.log"))
        assertThrows("nothing was turned off, so nothing may be claimed", IOException::class.java) { recovery.disableSuspects() }
    }

    /** 同一个模组连着几次都在场，仍然只是可疑 */
    @Test
    fun beingThereEveryTimeProvesNothing() {
        repeat(5) { attempt ->
            files.clues = shown(mod.id)
            assertEquals(ModCrashOutcome.Open, recovery.settle(kotlinCrash("$attempt.log")))
            assertEquals(listOf(mod.manifest.name), recovery.suspects("$attempt.log"))
        }
        assertTrue(found(mod.id).switchedOn)
    }

    /** 崩溃日志没写成就没有报告，只能靠模组这边记下的 */
    @Test
    fun aCrashWithoutAReportIsSettledToo() {
        files.clues = shown(mod.id, other.id).copy(thrownBy = mod.id)
        assertEquals(ModCrashOutcome.Settled, recovery.settle(null))
        assertEquals(ModHalt.Crashed, found(mod.id).halt)
        assertNull(files.clues)
        assertEquals("a normal start", ModCrashOutcome.None, recovery.settle(null))
        files.clues = shown(other.id)
        repeat(2) { assertEquals("asked until the user decides, or it could crash forever", ModCrashOutcome.Open, recovery.settle(null)) }
        assertEquals(listOf("另一个"), recovery.suspects(""))
        files.clues = null
        assertEquals(ModCrashOutcome.None, recovery.settle(null))
        files.clues = shown(other.id).copy(thrownBy = other.id)
        assertEquals("one without a report says nothing about the next", ModCrashOutcome.Settled, recovery.settle(null))
    }

    @Test
    fun aFullDiskKeepsTheCulpritForSafeMode() {
        files.clues = shown(mod.id, other.id).copy(thrownBy = mod.id)
        val full = object : ModStore(folder.root) {
            override fun saveAll(mods: List<InstalledMod>): Unit = throw IOException("no space left")
        }
        assertEquals(ModCrashOutcome.Open, ModCrashRecovery(folder.root, full).settle(kotlinCrash("1.log")))
        assertTrue(found(mod.id).switchedOn)
        assertEquals(listOf(mod.manifest.name), recovery.suspects("1.log"))
        assertEquals(1, recovery.disableSuspects())
        assertFalse(found(mod.id).enabled)
    }

    /** 连名字都写不下来的时候，同一次启动里打开的安全模式仍然说得出是谁 */
    @Test
    fun namesThatCouldNotBeWrittenDownAreStillKnown() {
        files.clues = shown(mod.id).copy(thrownBy = mod.id)
        val occupied = File(folder.root, "suspects.json/occupied").apply { mkdirs() }
        assertEquals(ModCrashOutcome.Open, recovery.settle(kotlinCrash("full.log")))
        assertEquals(listOf(mod.manifest.name), ModCrashRecovery(folder.root).suspects("full.log"))
        occupied.parentFile?.deleteRecursively()
        assertEquals(1, ModCrashRecovery(folder.root).disableSuspects())
    }

    @Test
    fun aRecordThatGrewOutOfHandIsNotRead() {
        File(folder.root, "running.json").writeText("""{"thrownBy":"${mod.id}","message":"${"x".repeat(70_000)}"}""")
        assertEquals(ModCrashOutcome.Open, recovery.settle(kotlinCrash()))
        assertTrue(found(mod.id).switchedOn)
    }

    @Test
    fun aShaderOnTrialAnswersForTheCrash() {
        files.clues = ModCrashClues(mapOf(ModWork.Shader to setOf(mod.id), ModWork.Trial to setOf(mod.id)))
        assertEquals(ModCrashOutcome.Settled, recovery.settle(nativeReport("RenderThread")))
        assertEquals("SIGSEGV while its effect was shown", found(mod.id).haltMessage)
    }

    @Test
    fun aNormalStartOnlyTidiesUp() {
        files.clues = ModCrashClues(mapOf(ModWork.Sound to setOf(mod.id)))
        assertEquals(ModCrashOutcome.None, recovery.settle(null))
        assertNull("the next crash must not be blamed on this run", files.clues)
        assertTrue(found(mod.id).switchedOn)
        assertEquals("nothing is known about this crash", ModCrashOutcome.Open, recovery.settle(kotlinCrash()))
    }

    @Test
    fun aRecordThatCannotBeReadOrWrittenOpensSafeMode() {
        File(folder.root, "running.json").writeText("{")
        assertEquals(ModCrashOutcome.Open, recovery.settle(kotlinCrash("1.log")))

        val index = File(folder.root, "index.json")
        files.clues = shown(mod.id).copy(thrownBy = mod.id)
        index.delete()
        File(index, "occupied").mkdirs()
        assertEquals(ModCrashOutcome.Open, recovery.settle(kotlinCrash("2.log")))
        files.suspects = ModSuspects("3.log", setOf(mod.id))
        assertEquals(emptyList<String>(), recovery.suspects("3.log"))
        assertThrows(IOException::class.java) { recovery.disableSuspects() }
    }
}
