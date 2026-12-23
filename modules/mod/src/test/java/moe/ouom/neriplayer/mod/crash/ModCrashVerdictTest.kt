package moe.ouom.neriplayer.mod.crash

import org.junit.Assert.assertEquals
import org.junit.Test

class ModCrashVerdictTest {
    private val sound = nativeReport("AudioTrack", "Mod work: sound effects")
    private val drawing = nativeReport("RenderThread")
    private val kotlin = ModCrashReport("crash.log", native = false, "Thread: main")

    private fun judge(report: ModCrashReport, clues: ModCrashClues = ModCrashClues(), trials: Set<String> = emptySet(), doubted: Set<String> = emptySet()) =
        ModCrashVerdict.of(report, clues, trials, doubted)

    private fun using(work: ModWork, vararg modIds: String) = ModCrashClues(mapOf(work to modIds.toSet()))

    @Test
    fun theModWhoseContentThrewIsGuilty() {
        val clues = using(ModWork.View, "a.b", "c.d").copy(thrownBy = "c.d", inView = true, onMain = true)
        assertEquals(ModCrashVerdict(setOf("c.d")), judge(kotlin, clues))
    }

    @Test
    fun aCrashInModContentIsPinnedOnTheOnlyOneShown() {
        val one = using(ModWork.View, "a.b").copy(inView = true)
        assertEquals(ModCrashVerdict(setOf("a.b")), judge(kotlin, one))
        val two = using(ModWork.View, "a.b", "c.d").copy(inView = true)
        assertEquals("nobody is turned off by guessing", ModCrashVerdict(suspects = setOf("a.b", "c.d")), judge(kotlin, two))
    }

    @Test
    fun aCrashElsewhereOnTheMainThreadIsOnlySuspicious() {
        val shown = using(ModWork.View, "a.b").copy(onMain = true)
        assertEquals(ModCrashVerdict(suspects = setOf("a.b")), judge(kotlin, shown))
        assertEquals("a background thread draws nothing", ModCrashVerdict(), judge(kotlin, shown.copy(onMain = false)))
    }

    @Test
    fun beingThereTwiceInARowIsEnough() {
        val shown = using(ModWork.View, "a.b", "c.d").copy(onMain = true)
        assertEquals(ModCrashVerdict(setOf("c.d")), judge(kotlin, shown, doubted = setOf("c.d", "e.f")))
        assertEquals(ModCrashVerdict(), judge(kotlin, ModCrashClues(onMain = true), doubted = setOf("a.b")))
    }

    @Test
    fun soundEffectsAnswerForACrashInTheirChain() {
        assertEquals(ModCrashVerdict(setOf("a.b")), judge(sound, using(ModWork.Sound, "a.b")))
        assertEquals(ModCrashVerdict(suspects = setOf("a.b", "c.d")), judge(sound, using(ModWork.Sound, "a.b", "c.d")))
        assertEquals("the chain was not at work", ModCrashVerdict(), judge(nativeReport("AudioTrack"), using(ModWork.Sound, "a.b")))
    }

    @Test
    fun aShaderAnswersForACrashDuringItsTrial() {
        assertEquals(ModCrashVerdict(setOf("a.b")), judge(drawing, using(ModWork.Shader, "a.b", "c.d"), trials = setOf("a.b")))
        assertEquals("it drew well before", ModCrashVerdict(suspects = setOf("a.b")), judge(drawing, using(ModWork.Shader, "a.b")))
        assertEquals(ModCrashVerdict(setOf("a.b")), judge(drawing, using(ModWork.Shader, "a.b"), doubted = setOf("a.b")))
        assertEquals("a trial has nothing to do with Kotlin code", ModCrashVerdict(), judge(kotlin, trials = setOf("a.b")))
    }

    /** 只有原生的崩溃处理器写的那一行才算，歌名里也可能有这几个字 */
    @Test
    fun textInAnExceptionProvesNothing() {
        val report = ModCrashReport("crash.log", native = false, "Message: Mod work: sound effects\nThread: RenderThread")
        assertEquals(ModCrashVerdict(), judge(report, using(ModWork.Sound, "a.b"), trials = setOf("a.b")))
    }

    @Test
    fun theReasonIsReadable() {
        assertEquals("SIGSEGV in its sound effects", sound.describe(ModCrashClues()))
        assertEquals("SIGSEGV while its effect was shown", drawing.describe(ModCrashClues()))
        assertEquals("IOException: no", kotlin.describe(ModCrashClues(message = "IOException: no")))
        assertEquals("native crash while its effect was shown", ModCrashReport("a", native = true, "").describe(ModCrashClues()))
    }
}

internal fun nativeReport(thread: String, line: String = "", name: String = "native.log") =
    ModCrashReport(name, native = true, "=== Native Crash Report ===\nThread: $thread\n$line\nSignal: SIGSEGV\n")
