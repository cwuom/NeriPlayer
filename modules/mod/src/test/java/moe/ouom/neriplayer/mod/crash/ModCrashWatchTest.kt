package moe.ouom.neriplayer.mod.crash

import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class ModCrashWatchTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val directory by lazy { File(folder.root, "mods") }
    private val files by lazy { ModCrashFiles(directory) }

    @Before
    @After
    fun forget() = ModCrashWatch.reset()

    private fun watching(block: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) {
        val watch = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { ModCrashWatch.keep(directory) }
        block()
        watch.cancel()
    }

    @Test
    fun effectsInUseAreWrittenDownAndContentIsNot() = watching {
        ModCrashWatch.enter(ModWork.View, "a.b")
        assertFalse("scrolling must not write to the disk", directory.exists())
        ModCrashWatch.replace(ModWork.Sound, setOf("a.b", "c.d"))
        assertEquals(mapOf(ModWork.Sound to setOf("a.b", "c.d")), files.clues?.active)
        ModCrashWatch.during(ModWork.Shader, "e.f") {
            assertEquals(setOf("e.f"), files.clues?.active?.get(ModWork.Shader))
        }
        ModCrashWatch.replace(ModWork.Sound, emptySet())
        assertEquals(emptyMap<ModWork, Set<String>>(), files.clues?.active)
    }

    @Test
    fun aModShownTwiceStaysUntilBothAreGone() {
        repeat(2) { ModCrashWatch.enter(ModWork.View, "a.b") }
        ModCrashWatch.leave(ModWork.View, "a.b")
        assertEquals(setOf("a.b"), ModCrashWatch.cluesOf(IllegalStateException(), onMain = true).active[ModWork.View])
        ModCrashWatch.leave(ModWork.View, "a.b")
        ModCrashWatch.leave(ModWork.View, "a.b")
        assertTrue(ModCrashWatch.cluesOf(IllegalStateException(), onMain = true).active.isEmpty())
    }

    @Test
    fun theCrashItselfIsWrittenWithEverythingKnown() = watching {
        val error = IllegalStateException("boom")
        ModCrashWatch.enter(ModWork.View, "a.b")
        ModCrashWatch.enter(ModWork.View, "c.d")
        ModCrashWatch.passing("c.d", error)
        ModCrashWatch.passing("a.b", error)
        ModCrashWatch.crashed(RuntimeException("wrapped", error), onMain = true)
        val clues = files.clues
        assertEquals("the innermost one saw it first", "c.d", clues?.thrownBy)
        assertEquals(mapOf(ModWork.View to setOf("a.b", "c.d")), clues?.active)
        assertEquals(listOf(true, "RuntimeException: wrapped"), listOf(clues?.onMain, clues?.message))
        ModCrashWatch.replace(ModWork.Sound, setOf("e.f"))
        assertEquals("nothing may overwrite it afterwards", clues, files.clues)
    }

    /** 被外面接住的异常不算，后来那次崩溃和它没有关系 */
    @Test
    fun anExceptionThatWasCaughtIsForgotten() = watching {
        ModCrashWatch.passing("a.b", IllegalStateException("caught"))
        ModCrashWatch.replace(ModWork.Sound, setOf("a.b"))
        ModCrashWatch.replace(ModWork.Sound, emptySet())
        ModCrashWatch.crashed(OutOfMemoryError(), onMain = false)
        assertNull("no mod had anything to do with it", files.clues)
    }

    @Test
    fun framesOfModContentAreRecognised() {
        val error = IllegalArgumentException("bad size", IllegalStateException().apply {
            stackTrace = arrayOf(StackTraceElement("moe.ouom.neriplayer.ui.screen.mod.page.PageBlocksKt", "PageGrid", "PageBlocks.kt", 7))
        })
        assertTrue(ModCrashWatch.cluesOf(error, onMain = true).inView)
        for (own in listOf("ModListPageKt", "place.ModMenuDeskKt", "ask.ModAskBoxKt", "page.ModBarButtonsKt")) {
            val error = IllegalStateException().apply { stackTrace = arrayOf(StackTraceElement("moe.ouom.neriplayer.ui.screen.mod.$own", "Row", "Row.kt", 7)) }
            assertFalse("$own is not inside the content of one mod", ModCrashWatch.cluesOf(error, onMain = true).inView)
        }
        assertFalse("a cause that points back at itself ends", ModCrashWatch.cluesOf(circular(), onMain = true).inView)
    }

    /** 谁把内存用完了，和最后是谁没要到，没有关系 */
    @Test
    fun runningOutOfMemoryPointsAtNobody() {
        val error = OutOfMemoryError().apply {
            stackTrace = arrayOf(StackTraceElement("moe.ouom.neriplayer.ui.screen.mod.page.PageBlocksKt", "PageGrid", "PageBlocks.kt", 7))
        }
        ModCrashWatch.enter(ModWork.View, "a.b")
        ModCrashWatch.passing("a.b", error)
        val clues = ModCrashWatch.cluesOf(RuntimeException(error), onMain = true)
        assertEquals(ModCrashClues(mapOf(ModWork.View to setOf("a.b")), onMain = true, message = clues.message), clues)
    }

    private fun circular(): Throwable {
        val inner = IllegalStateException()
        return IllegalStateException(inner).also(inner::initCause)
    }

    @Test
    fun aFullDiskDoesNotMakeItWorse() = watching {
        directory.parentFile?.mkdirs()
        directory.writeText("not a folder")
        ModCrashWatch.replace(ModWork.Sound, setOf("a.b"))
        ModCrashWatch.crashed(IllegalStateException(), onMain = true)
        assertNull(files.clues)
    }
}
