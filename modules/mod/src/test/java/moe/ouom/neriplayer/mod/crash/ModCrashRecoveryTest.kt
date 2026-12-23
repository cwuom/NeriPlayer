package moe.ouom.neriplayer.mod.crash

import java.io.File
import java.io.IOException
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.store.EffectLedger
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
    private var clock = 1_000_000L
    private val store by lazy { ModStore(folder.root) }
    private val files by lazy { ModCrashFiles(folder.root) }
    private val recovery by lazy { ModCrashRecovery(folder.root) { clock } }
    private val mod = InstalledMod(ModManifestParser.parse(ModTestHarness.neri("")), "abc", enabled = true)
    private val other = mod.copy(manifest = mod.manifest.copy(id = "com.example.other", name = "另一个"))

    @Before
    fun install() = store.saveAll(listOf(mod, other))

    private fun found(id: String) = store.readAll().first { it.id == id }

    private fun kotlinCrash(name: String = "crash.log") = ModCrashReport(name, clock, ModCrashKind.Kotlin, "Thread: main")

    private fun shown(vararg modIds: String) = ModCrashClues(mapOf(ModWork.View to modIds.toSet()), inView = true, onMain = true, message = "IllegalStateException: boom")

    @Test
    fun theModBehindTheCrashIsTurnedOffAndTheRestStays() {
        files.clues = shown(mod.id, other.id).copy(thrownBy = other.id)
        assertTrue("the app can start normally", recovery.settle(kotlinCrash()))
        val halted = found(other.id)
        assertEquals(ModHalt.Crashed, halted.halt)
        assertEquals("IllegalStateException: boom", halted.haltMessage)
        assertTrue("the user is told about it", halted.haltNews)
        assertFalse(halted.switchedOn)
        assertTrue(found(mod.id).switchedOn)
        assertNull(files.clues)
    }

    /** 每一次照常启动都至少少了一个开着的模组，所以怎么也绕不成圈 */
    @Test
    fun crashingAgainWithoutARunningModOpensSafeMode() {
        val clues = shown(mod.id).copy(thrownBy = mod.id)
        files.clues = clues
        assertTrue(recovery.settle(kotlinCrash("1.log")))
        files.clues = clues
        assertFalse(recovery.settle(kotlinCrash("2.log")))
    }

    @Test
    fun suspectsAreNamedAndOnlyTheUserDecides() {
        files.clues = shown(mod.id, other.id)
        assertFalse(recovery.settle(kotlinCrash()))
        assertTrue(found(mod.id).switchedOn && found(other.id).switchedOn)
        assertEquals(listOf(mod.manifest.name, "另一个"), recovery.suspects("crash.log"))
        assertEquals("another crash has nothing to do with them", emptyList<String>(), recovery.suspects("earlier.log"))
        assertFalse("opening safe mode again asks nothing new", recovery.settle(kotlinCrash()))

        assertEquals(2, recovery.disableSuspects())
        assertEquals(listOf(false, false), store.readAll().map(InstalledMod::enabled))
        assertNull("the user did it, nothing to tell", found(mod.id).halt)
        assertEquals(emptyList<String>(), recovery.suspects("crash.log"))
        assertThrows("nothing was turned off, so nothing may be claimed", IOException::class.java) { recovery.disableSuspects() }
    }

    private val third = mod.copy(manifest = mod.manifest.copy(id = "com.example.third"))

    /** 第一次有两个在场，第二次换了一个，两次都在的只剩 [mod]。[between] 是两次崩溃之间发生的事 */
    private fun crashTwice(between: () -> Unit = {}): Boolean {
        store.saveAll(listOf(mod, other, third))
        files.clues = shown(mod.id, other.id)
        assertFalse(recovery.settle(kotlinCrash("1.log")))
        clock += 60_000
        between()
        files.clues = shown(mod.id, third.id)
        return recovery.settle(kotlinCrash("2.log"))
    }

    @Test
    fun theOnlyOneThereBothTimesIsTurnedOff() {
        assertTrue(crashTwice())
        assertEquals(listOf(ModHalt.Crashed, null, null), listOf(mod, other, third).map { found(it.id).halt })
    }

    @Test
    fun anOldSuspicionIsWorthNothing() {
        assertFalse("hours apart", crashTwice { clock += 3_600_000 })
        assertFalse("something else crashed in between", crashTwice { recovery.settle(ModCrashReport("anr.log", clock, ModCrashKind.Other)) })
        assertFalse("turned on again by the user", crashTwice { store.saveAll(store.readAll().map { it.copy(activatedAt = clock) }) })
        assertFalse("updated", crashTwice { store.saveAll(store.readAll().map { it.copy(sha256 = "def") }) })
    }

    /** 第二天才重新打开，也要按崩溃的时刻算 */
    @Test
    fun theTimeOfTheCrashCountsNotTheTimeOfTheNextStart() {
        store.saveAll(listOf(mod, other, third))
        val (first, second) = kotlinCrash("1.log") to kotlinCrash("2.log")
        files.clues = shown(mod.id, other.id)
        recovery.settle(first)
        clock += 24 * 3_600_000
        files.clues = shown(mod.id, third.id)
        assertTrue(recovery.settle(second))
    }

    /** 崩溃日志没写成就没有报告，也不会进安全模式，只能靠模组这边记下的 */
    @Test
    fun aCrashWithoutAReportIsSettledToo() {
        files.clues = shown(mod.id, other.id).copy(thrownBy = mod.id)
        assertTrue(recovery.settle(null))
        assertEquals(ModHalt.Crashed, found(mod.id).halt)
        assertNull(files.clues)
        assertFalse(recovery.settle(null))
    }

    @Test
    fun aFullDiskKeepsTheCulpritForSafeMode() {
        files.clues = shown(mod.id, other.id).copy(thrownBy = mod.id)
        val full = object : ModStore(folder.root) {
            override fun saveAll(mods: List<InstalledMod>): Unit = throw IOException("no space left")
        }
        assertFalse(ModCrashRecovery(folder.root, full) { clock }.settle(kotlinCrash("1.log")))
        assertTrue(found(mod.id).switchedOn)
        assertEquals(listOf(mod.manifest.name), recovery.suspects("1.log"))
        assertEquals(1, recovery.disableSuspects())
        assertFalse(found(mod.id).enabled)
    }

    @Test
    fun aShaderOnTrialIsFoundInTheLedger() {
        EffectLedger(File(folder.root, ModCrashRecovery.EFFECTS)).begin("${mod.id}/background")
        assertTrue(recovery.settle(nativeReport("RenderThread", at = clock)))
        assertEquals("SIGSEGV while its effect was shown", found(mod.id).haltMessage)
    }

    @Test
    fun aNormalStartOnlyTidiesUp() {
        files.clues = ModCrashClues(mapOf(ModWork.Sound to setOf(mod.id)))
        assertFalse(recovery.settle(null))
        assertNull("the next crash must not be blamed on this run", files.clues)
        assertTrue(found(mod.id).switchedOn)
        assertFalse("nothing is known about this crash", recovery.settle(kotlinCrash()))
    }

    @Test
    fun aRecordThatCannotBeReadOrWrittenOpensSafeMode() {
        File(folder.root, "running.json").writeText("{")
        assertFalse(recovery.settle(kotlinCrash("1.log")))

        val index = File(folder.root, "index.json")
        files.clues = shown(mod.id).copy(thrownBy = mod.id)
        index.delete()
        File(index, "occupied").mkdirs()
        assertFalse(recovery.settle(kotlinCrash("2.log")))
        files.suspects = ModSuspects("3.log", mapOf(mod.id to mod.sha256), clock)
        assertEquals(emptyList<String>(), recovery.suspects("3.log"))
        assertThrows(IOException::class.java) { recovery.disableSuspects() }
    }
}
