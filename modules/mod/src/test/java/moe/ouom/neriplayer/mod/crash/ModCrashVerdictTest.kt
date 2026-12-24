package moe.ouom.neriplayer.mod.crash

import org.junit.Assert.assertEquals
import org.junit.Test

class ModCrashVerdictTest {
    private val sound = nativeReport("AudioTrack", "Mod work: sound effects")
    private val drawing = nativeReport("RenderThread")
    private val kotlin = ModCrashReport("crash.log", ModCrashKind.Kotlin, "Thread: main")

    private fun judge(report: ModCrashReport, clues: ModCrashClues = ModCrashClues(), trials: Set<String> = emptySet()) =
        ModCrashVerdict.of(report, clues.copy(active = clues.active + (ModWork.Trial to trials)))

    private fun using(work: ModWork, vararg modIds: String) = ModCrashClues(mapOf(work to modIds.toSet()))
    private fun guilty(modId: String) = ModCrashVerdict(modId)
    private fun suspects(vararg modIds: String) = ModCrashVerdict(suspects = modIds.toSet())

    @Test
    fun theModWhoseContentThrewIsGuilty() {
        val clues = using(ModWork.View, "a.b", "c.d").copy(thrownBy = "c.d", onMain = true)
        assertEquals(guilty("c.d"), judge(kotlin, clues))
        assertEquals("a freeze is nobody's fault", ModCrashVerdict(), judge(ModCrashReport("anr.log", ModCrashKind.Other), clues))
    }

    /** 应用自己的毛病出现时，正好开着的模组不能被牵连 */
    @Test
    fun beingOnTheScreenIsNeverEnough() {
        val shown = using(ModWork.View, "a.b").copy(onMain = true)
        assertEquals(suspects("a.b"), judge(kotlin, shown))
        assertEquals("a background thread draws nothing", ModCrashVerdict(), judge(kotlin, shown.copy(onMain = false)))
        assertEquals("a trial has nothing to do with Kotlin code", ModCrashVerdict(), judge(kotlin, trials = setOf("a.b")))
    }

    /** 内存用完时，正好轮到谁谁就出错 */
    @Test
    fun runningOutOfMemoryIsNobodysFault() {
        val full = ModCrashReport("native.log", ModCrashKind.Native, "=== Native Crash Report ===\nReason: std::bad_alloc\nThread: AudioTrack\nMod work: sound effects\n")
        assertEquals(ModCrashVerdict(), judge(full, using(ModWork.Sound, "a.b")))
    }

    @Test
    fun soundEffectsAnswerForACrashInTheirChain() {
        assertEquals(guilty("a.b"), judge(sound, using(ModWork.Sound, "a.b")))
        assertEquals("either chain could still be at work", suspects("a.b", "c.d"), judge(sound, using(ModWork.Sound, "a.b", "c.d")))
        assertEquals("the chain was not at work", ModCrashVerdict(), judge(nativeReport("AudioTrack"), using(ModWork.Sound, "a.b")))
    }

    @Test
    fun aShaderAnswersForACrashDuringItsTrial() {
        assertEquals(guilty("a.b"), judge(drawing, using(ModWork.Shader, "a.b"), trials = setOf("a.b")))
        assertEquals("it is not drawn yet", suspects("a.b"), judge(drawing, trials = setOf("a.b")))
        assertEquals("another one was drawn as well", suspects("a.b", "c.d"), judge(drawing, using(ModWork.Shader, "a.b", "c.d"), trials = setOf("a.b")))
        assertEquals("either of them could be it", suspects("a.b", "c.d"), judge(drawing, trials = setOf("a.b", "c.d")))
        assertEquals("it is still being compiled", suspects("a.b"), judge(drawing, using(ModWork.Compile, "a.b"), trials = setOf("a.b")))
        val both = ModCrashClues(mapOf(ModWork.Compile to setOf("a.b"), ModWork.Shader to setOf("a.b")))
        assertEquals("the one on trial is not drawn yet, another one of the mod is", suspects("a.b"), judge(drawing, both, trials = setOf("a.b")))
        assertEquals("it drew well before", suspects("a.b"), judge(drawing, using(ModWork.Shader, "a.b")))
    }

    /** 着色器在后台的线程里编译，那里还有别的事在做 */
    @Test
    fun aNativeCrashWhereShadersAreCompiledIsOnlySuspicious() {
        val background = nativeReport("DefaultDispatch")
        assertEquals(suspects("a.b", "c.d"), judge(background, using(ModWork.Shader, "c.d"), trials = setOf("a.b")))
        assertEquals("no mod has work on this thread", ModCrashVerdict(), judge(nativeReport("ExoPlayer"), using(ModWork.Shader, "c.d"), trials = setOf("a.b")))
    }

    /** 崩溃报告没写成，只有系统说应用崩溃了 */
    @Test
    fun withoutAReportEverythingAtWorkIsSuspicious() {
        val clues = ModCrashClues(mapOf(ModWork.Sound to setOf("a.b"), ModWork.Shader to setOf("c.d"), ModWork.Compile to setOf("e.f")))
        assertEquals(suspects("a.b", "c.d", "e.f", "g.h"), judge(ModCrashReport("", ModCrashKind.Native), clues, trials = setOf("g.h")))
        assertEquals("not even a single one is certain", suspects("a.b"), judge(ModCrashReport("", ModCrashKind.Native), using(ModWork.Sound, "a.b")))
    }

    /** 只有原生的崩溃处理器写的那一行才算，歌名里也可能有这几个字 */
    @Test
    fun textInAnExceptionProvesNothing() {
        val report = ModCrashReport("crash.log", ModCrashKind.Kotlin, "Message: Mod work: sound effects\nThread: RenderThread")
        assertEquals(ModCrashVerdict(), judge(report, using(ModWork.Sound, "a.b"), trials = setOf("a.b")))
    }

    @Test
    fun theReasonIsReadable() {
        assertEquals("SIGSEGV in its sound effects", sound.describe(ModCrashClues()))
        assertEquals("SIGSEGV while its effect was shown", drawing.describe(ModCrashClues()))
        assertEquals("IOException: no", kotlin.describe(ModCrashClues(message = "IOException: no")))
        assertEquals("native crash while its effect was shown", ModCrashReport("a", ModCrashKind.Native).describe(ModCrashClues()))
    }
}

internal fun nativeReport(thread: String, line: String = "", name: String = "native.log") =
    ModCrashReport(name, ModCrashKind.Native, "=== Native Crash Report ===\nThread: $thread\n$line\nSignal: SIGSEGV\n")
