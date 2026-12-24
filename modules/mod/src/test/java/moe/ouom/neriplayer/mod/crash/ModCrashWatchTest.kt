package moe.ouom.neriplayer.mod.crash

import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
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
        ModCrashWatch.join(ModWork.Sound, setOf("a.b"))
        ModCrashWatch.join(ModWork.Sound, setOf("c.d", "a.b"))
        assertEquals("the old chain may still be fading out", mapOf(ModWork.Sound to setOf("a.b", "c.d")), files.clues?.active)
        ModCrashWatch.during(ModWork.Shader, "e.f") {
            // 着色器的记录由旁边的协程来写，让它先跑
            yield()
            assertEquals(setOf("e.f"), files.clues?.active?.get(ModWork.Shader))
        }
        yield()
        assertEquals(setOf(ModWork.Sound), files.clues?.active?.keys)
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
        ModCrashWatch.join(ModWork.Sound, setOf("e.f"))
        assertEquals("nothing may overwrite it afterwards", clues, files.clues)
    }

    /** 退出安全模式时模组系统已经启动了，磁盘上那份可能还是上次的 */
    @Test
    fun theDecisionAboutTheLastCrashKeepsWhatIsInUseNow() = runTest {
        val last = ModCrashClues(message = "IllegalStateException: boom")
        files.clues = last
        ModCrashWatch.forgetLast(directory)
        assertNull("no mods are running", files.clues)

        files.clues = last
        ModCrashWatch.open(files)
        ModCrashWatch.forgetLast(directory)
        assertNull("nothing was written since", files.clues)

        ModCrashWatch.join(ModWork.Sound, setOf("a.b"))
        ModCrashWatch.forgetLast(directory)
        assertEquals(mapOf(ModWork.Sound to setOf("a.b")), files.clues?.active)
    }

    /** 音效要等到真的写好了才能开始，别的线程正在写也一样 */
    @Test
    fun aRecordStillBeingWrittenIsWaitedFor() = runBlocking {
        val writing = CountDownLatch(1)
        val go = CountDownLatch(1)
        ModCrashWatch.open(object : ModCrashFiles(directory) {
            override var clues: ModCrashClues?
                get() = super.clues
                set(value) {
                    writing.countDown()
                    go.await()
                    super.clues = value
                }
        })
        val first = launch(Dispatchers.IO) { ModCrashWatch.join(ModWork.Sound, setOf("a.b")) }
        withContext(Dispatchers.IO) { writing.await() }
        val second = async(Dispatchers.IO) { ModCrashWatch.join(ModWork.Sound, setOf("a.b")).let { files.clues?.active } }
        val early = second.endsWithoutWaiting()
        go.countDown()
        assertFalse("the file is not there yet", early)
        assertEquals(mapOf(ModWork.Sound to setOf("a.b")), second.await())
        first.join()
    }

    /** 页面刚停下，没有它的那一份正在写，这时又回来接着画。没等它写完的话，磁盘上最后就没有它 */
    @Test
    fun comingBackWhileTheRecordIsWrittenWritesItAgain() = runBlocking {
        val writing = CountDownLatch(1)
        val go = CountDownLatch(1)
        ModCrashWatch.open(object : ModCrashFiles(directory) {
            override var clues: ModCrashClues?
                get() = super.clues
                set(value) {
                    if (value?.active?.isEmpty() == true) {
                        writing.countDown()
                        go.await()
                    }
                    super.clues = value
                }
        })
        ModCrashWatch.enter(ModWork.Shader, "a.b")
        ModCrashWatch.settle()
        ModCrashWatch.leave(ModWork.Shader, "a.b")
        val stopped = launch(Dispatchers.IO) { ModCrashWatch.catchUp() }
        withContext(Dispatchers.IO) { writing.await() }
        ModCrashWatch.enter(ModWork.Shader, "a.b")
        val resumed = async(Dispatchers.IO) { ModCrashWatch.settle().let { files.clues?.active } }
        val early = resumed.endsWithoutWaiting()
        go.countDown()
        assertFalse("the older record would be the last one", early)
        assertEquals(mapOf(ModWork.Shader to setOf("a.b")), resumed.await())
        stopped.join()
    }

    /** 真的在等锁了才往下走。没有等就做完了的话返回 true */
    private suspend fun Deferred<*>.endsWithoutWaiting(): Boolean {
        fun isWaiting() = Thread.getAllStackTraces().any { (thread, stack) ->
            thread.state == Thread.State.BLOCKED && stack.any { it.className == ModCrashWatch::class.java.name }
        }
        withTimeout(10_000) { while (!isCompleted && !isWaiting()) delay(5) }
        return isCompleted
    }

    /** 记不下来的时候要说一声，音效就先不用了 */
    @Test
    fun aRecordThatCannotBeWrittenIsReported() = runTest {
        ModCrashWatch.open(files)
        val occupied = File(directory, "running.json/occupied").apply { mkdirs() }
        assertFalse(ModCrashWatch.join(ModWork.Sound, setOf("a.b")))
        occupied.parentFile?.deleteRecursively()
        assertTrue(ModCrashWatch.join(ModWork.Sound, setOf("a.b")))
        assertEquals(mapOf(ModWork.Sound to setOf("a.b")), files.clues?.active)
    }

    @Test
    fun whatIsOnTrialIsWrittenDownUntilItIsOver() = watching {
        ModCrashWatch.trying(setOf("a.b", "c.d"))
        ModCrashWatch.settle()
        assertEquals(mapOf(ModWork.Trial to setOf("a.b", "c.d")), files.clues?.active)
        ModCrashWatch.trying(emptySet())
        ModCrashWatch.settle()
        assertEquals(emptyMap<ModWork, Set<String>>(), files.clues?.active)
    }

    /** 编译器可能带着整个应用一起崩溃，所以要先写下来 */
    @Test
    fun aCompilationIsWrittenDownBeforeItStarts() = runTest {
        ModCrashWatch.open(files)
        ModCrashWatch.compiling("a.b") { assertEquals(mapOf(ModWork.Compile to setOf("a.b")), files.clues?.active) }
        assertTrue(ModCrashWatch.cluesOf(IllegalStateException(), onMain = false).active.isEmpty())
    }

    /** 被外面接住的异常不算，后来那次崩溃和它没有关系 */
    @Test
    fun anExceptionThatWasCaughtIsForgotten() = watching {
        ModCrashWatch.passing("a.b", IllegalStateException("caught"))
        ModCrashWatch.during(ModWork.Shader, "a.b") {}
        ModCrashWatch.crashed(OutOfMemoryError(), onMain = false)
        assertNull("no mod had anything to do with it", files.clues)
    }

    @Test
    fun strangeExceptionsAreWrittenDownToo() {
        assertNull("a cause that points back at itself ends", ModCrashWatch.cluesOf(circular(), onMain = true).thrownBy)
        assertEquals(500, ModCrashWatch.cluesOf(IllegalStateException("x".repeat(9_000)), onMain = true).message.length)
    }

    /** 谁把内存用完了，和最后是谁没要到，没有关系 */
    @Test
    fun runningOutOfMemoryPointsAtNobody() {
        val error = OutOfMemoryError()
        ModCrashWatch.enter(ModWork.View, "a.b")
        ModCrashWatch.passing("a.b", error)
        val clues = ModCrashWatch.cluesOf(RuntimeException(error), onMain = true)
        assertEquals(ModCrashClues(mapOf(ModWork.View to setOf("a.b")), onMain = true, message = clues.message), clues)
    }

    private fun circular(): Throwable {
        val inner = IllegalStateException()
        return IllegalStateException(inner).also(inner::initCause)
    }

    /** 旧的那份只说到前一个模组，换上新的音效以后再崩溃就怪错了 */
    @Test
    fun aRecordThatCouldNotBeUpdatedIsNotLeftBehind() = runTest {
        var full = false
        ModCrashWatch.open(object : ModCrashFiles(directory) {
            override var clues: ModCrashClues?
                get() = super.clues
                set(value) {
                    if (full && value != null) throw IOException("no space left")
                    super.clues = value
                }
        })
        ModCrashWatch.join(ModWork.Sound, setOf("a.b"))
        assertEquals("written before the sound starts", mapOf(ModWork.Sound to setOf("a.b")), files.clues?.active)
        full = true
        ModCrashWatch.join(ModWork.Sound, setOf("c.d"))
        assertNull(files.clues)
        full = false
        ModCrashWatch.join(ModWork.Sound, setOf("c.d"))
        assertEquals("there is room again", mapOf(ModWork.Sound to setOf("a.b", "c.d")), files.clues?.active)
        full = true
        ModCrashWatch.join(ModWork.Sound, setOf("e.f"))
        full = false
        ModCrashWatch.enter(ModWork.View, "a.b")
        ModCrashWatch.catchUp()
        assertNull("not at every move of a page", files.clues)
        val later = System.nanoTime() + 60_000_000_000L
        ModCrashWatch.clock = { later }
        ModCrashWatch.catchUp()
        assertEquals("nothing else has to change", setOf("a.b", "c.d", "e.f"), files.clues?.active?.get(ModWork.Sound))
    }

    /** 只试了一下就换回来的着色器，不能一直留在记录里 */
    @Test
    fun aShortVisitDoesNotStayInTheRecord() = runTest {
        ModCrashWatch.open(object : ModCrashFiles(directory) {
            override var clues: ModCrashClues?
                get() = super.clues
                set(value) {
                    super.clues = value
                    // 正写着的时候它已经用完了
                    if (value?.active?.containsKey(ModWork.Shader) == true) ModCrashWatch.leave(ModWork.Shader, "e.f")
                }
        })
        ModCrashWatch.join(ModWork.Sound, setOf("a.b"))
        val watch = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { ModCrashWatch.keep(directory) }
        ModCrashWatch.enter(ModWork.Shader, "e.f")
        yield()
        assertEquals(setOf(ModWork.Sound), files.clues?.active?.keys)
        watch.cancel()
    }

    @Test
    fun aFullDiskDoesNotMakeItWorse() = watching {
        directory.parentFile?.mkdirs()
        directory.writeText("not a folder")
        ModCrashWatch.join(ModWork.Sound, setOf("a.b"))
        ModCrashWatch.crashed(IllegalStateException(), onMain = true)
        assertNull(files.clues)
    }
}
