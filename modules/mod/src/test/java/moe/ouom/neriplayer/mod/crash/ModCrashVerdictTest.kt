package moe.ouom.neriplayer.mod.crash

import org.junit.Assert.assertEquals
import org.junit.Test

class ModCrashVerdictTest {
    private val sound = nativeReport("AudioTrack", "Mod work: sound effects")
    private val drawing = nativeReport("RenderThread")
    private val kotlin = ModCrashReport("crash.log", 0, ModCrashKind.Kotlin, "Thread: main")

    private fun judge(report: ModCrashReport, clues: ModCrashClues = ModCrashClues(), trials: Set<String> = emptySet(), doubted: Set<String> = emptySet()) =
        ModCrashVerdict.of(report, clues, trials, doubted)

    private fun using(work: ModWork, vararg modIds: String) = ModCrashClues(mapOf(work to modIds.toSet()))
    private fun guilty(modId: String) = ModCrashVerdict(modId)
    private fun suspects(vararg modIds: String) = ModCrashVerdict(suspects = modIds.toSet())

    @Test
    fun theModWhoseContentThrewIsGuilty() {
        val clues = using(ModWork.View, "a.b", "c.d").copy(thrownBy = "c.d", inView = true, onMain = true)
        assertEquals(guilty("c.d"), judge(kotlin, clues))
        assertEquals("a freeze is nobody's fault", ModCrashVerdict(), judge(ModCrashReport("anr.log", 0, ModCrashKind.Other), clues))
    }

    @Test
    fun aCrashInModContentIsPinnedOnTheOnlyOneShown() {
        val one = using(ModWork.View, "a.b").copy(inView = true)
        assertEquals(guilty("a.b"), judge(kotlin, one))
        val two = using(ModWork.View, "a.b", "c.d").copy(inView = true)
        assertEquals("nobody is turned off by guessing", suspects("a.b", "c.d"), judge(kotlin, two))
        assertEquals("only one of them was there both times", guilty("c.d"), judge(kotlin, two, doubted = setOf("c.d", "e.f")))
        assertEquals("still two of them", suspects("a.b", "c.d"), judge(kotlin, two, doubted = setOf("a.b", "c.d")))
    }

    /** 应用自己的毛病连着出现时，正好开着的模组不能被牵连 */
    @Test
    fun beingOnTheScreenIsNeverEnough() {
        val shown = using(ModWork.View, "a.b").copy(onMain = true)
        assertEquals(suspects("a.b"), judge(kotlin, shown))
        assertEquals(suspects("a.b"), judge(kotlin, shown, doubted = setOf("a.b")))
        assertEquals("a background thread draws nothing", ModCrashVerdict(), judge(kotlin, shown.copy(onMain = false)))
        assertEquals(ModCrashVerdict(), judge(kotlin, ModCrashClues(onMain = true), doubted = setOf("a.b")))
    }

    @Test
    fun soundEffectsAnswerForACrashInTheirChain() {
        assertEquals(guilty("a.b"), judge(sound, using(ModWork.Sound, "a.b")))
        val two = using(ModWork.Sound, "a.b", "c.d")
        assertEquals(suspects("a.b", "c.d"), judge(sound, two))
        assertEquals("one of the two may not have been in the chain at all", suspects("a.b", "c.d"), judge(sound, two, doubted = setOf("a.b", "c.d")))
        assertEquals(guilty("a.b"), judge(sound, two, doubted = setOf("a.b")))
        assertEquals("the chain was not at work", ModCrashVerdict(), judge(nativeReport("AudioTrack"), using(ModWork.Sound, "a.b")))
    }

    @Test
    fun aShaderAnswersForACrashDuringItsTrial() {
        val shown = using(ModWork.Shader, "a.b", "c.d")
        assertEquals(guilty("a.b"), judge(drawing, shown, trials = setOf("a.b")))
        assertEquals("the list on the disk may lag behind", guilty("a.b"), judge(drawing, trials = setOf("a.b")))
        assertEquals("either of them could be it", suspects("a.b", "c.d"), judge(drawing, shown, trials = setOf("a.b", "c.d")))
        assertEquals("a trial has nothing to do with Kotlin code", ModCrashVerdict(), judge(kotlin, trials = setOf("a.b")))
    }

    @Test
    fun aShaderThatDrewWellBeforeIsOnlySuspicious() {
        assertEquals(suspects("a.b"), judge(drawing, using(ModWork.Shader, "a.b")))
        assertEquals("twice in a row", guilty("a.b"), judge(drawing, using(ModWork.Shader, "a.b", "c.d"), doubted = setOf("a.b")))
    }

    /** 着色器在后台的线程里编译，那里还有别的事在做 */
    @Test
    fun aNativeCrashElsewhereDuringATrialIsOnlySuspicious() {
        assertEquals(suspects("a.b"), judge(nativeReport("DefaultDispatch"), using(ModWork.Shader, "c.d"), trials = setOf("a.b"), doubted = setOf("a.b")))
        assertEquals(ModCrashVerdict(), judge(nativeReport("DefaultDispatch"), using(ModWork.Shader, "c.d")))
    }

    /** 只有原生的崩溃处理器写的那一行才算，歌名里也可能有这几个字 */
    @Test
    fun textInAnExceptionProvesNothing() {
        val report = ModCrashReport("crash.log", 0, ModCrashKind.Kotlin, "Message: Mod work: sound effects\nThread: RenderThread")
        assertEquals(ModCrashVerdict(), judge(report, using(ModWork.Sound, "a.b"), trials = setOf("a.b")))
    }

    @Test
    fun theReasonIsReadable() {
        assertEquals("SIGSEGV in its sound effects", sound.describe(ModCrashClues()))
        assertEquals("SIGSEGV while its effect was shown", drawing.describe(ModCrashClues()))
        assertEquals("IOException: no", kotlin.describe(ModCrashClues(message = "IOException: no")))
        assertEquals("native crash while its effect was shown", ModCrashReport("a", 0, ModCrashKind.Native).describe(ModCrashClues()))
    }
}

internal fun nativeReport(thread: String, line: String = "", name: String = "native.log", at: Long = 0) =
    ModCrashReport(name, at, ModCrashKind.Native, "=== Native Crash Report ===\nThread: $thread\n$line\nSignal: SIGSEGV\n")
