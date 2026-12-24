package moe.ouom.neriplayer.mod.sandbox

import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import moe.ouom.neriplayer.mod.engine.ScriptEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 两个进程共用的那块内存，iOS 版没有第二个进程，不跑这里的用例 */
class TurnBoardTest {
    /** 隔离进程崩溃以后，主进程还能从共用的内存里读出当时是谁在执行 */
    @Test
    fun withoutSharedMemoryModsStillRun() {
        val board = TurnBoard.create { throw IllegalStateException("cannot be mapped") }
        assertNull(board.memory)
        assertEquals(0, board.slotOf("a.b"))
        assertTrue("nobody can be named then", board.running().isEmpty())
        board.close()
    }

    @Test
    fun theBoardTellsWhichModsWereRunning() {
        val memory = ByteBuffer.allocate(2)
        var released = 0
        val board = TurnBoard(null, memory.asReadOnlyBuffer()) { released++ }
        val marks = TurnMarks()
        val watchdog = TurnWatchdog(60_000, System::currentTimeMillis, onTurn = marks::mark) {}
        val mods = listOf("a.b", "c.d", "e.f").associateWith { isolate(watchdog) }
        mods.forEach { (id, isolate) -> marks.seat(isolate, board.slotOf(id)) }
        assertEquals("a mod keeps its place", 0, board.slotOf("a.b"))

        mods.values.forEach(watchdog::enter)
        assertTrue("there is no memory yet", board.running().isEmpty())
        marks.open(memory)
        mods.values.forEach(watchdog::enter)
        assertEquals("the third one does not fit", setOf("a.b", "c.d"), board.running())
        watchdog.exit(mods.getValue("a.b"))
        assertEquals(setOf("c.d"), board.running())
        marks.leave(mods.getValue("c.d"))
        assertTrue("a stopped mod is not running", board.running().isEmpty())
        watchdog.enter(mods.getValue("c.d"))
        assertTrue(board.running().isEmpty())

        watchdog.enter(mods.getValue("a.b"))
        marks.clear()
        watchdog.enter(mods.getValue("a.b"))
        assertTrue("whoever got stuck was already named", board.running().isEmpty())
        marks.open(memory)
        watchdog.enter(mods.getValue("a.b"))
        assertEquals(setOf("a.b"), board.running())
        val restarted = isolate(watchdog)
        marks.seat(restarted, board.slotOf("a.b"))
        watchdog.enter(restarted)
        watchdog.exit(mods.getValue("a.b"))
        marks.leave(mods.getValue("a.b"))
        assertEquals("the old one is gone, the new one is at work", setOf("a.b"), board.running())
        watchdog.exit(restarted)
        assertTrue(board.running().isEmpty())
        repeat(2) { board.close() }
        assertEquals("nothing is read once the memory is gone", emptySet<String>() to 1, board.running() to released)
    }

    /** 叫它停下时，它可能还在执行。这时整个进程崩掉的话，不能只剩下旁边那个看着像是它弄的 */
    @Test
    fun aStoppedModCountsUntilItsLastTurnIsOver() {
        val memory = ByteBuffer.allocate(2)
        val board = TurnBoard(null, memory.asReadOnlyBuffer())
        val marks = TurnMarks().apply { open(memory) }
        val watchdog = TurnWatchdog(60_000, System::currentTimeMillis, onTurn = marks::mark) {}
        val busy = CountDownLatch(1)
        val go = CountDownLatch(1)
        val gone = CountDownLatch(1)
        var whileClosing = emptySet<String>()
        val engine = object : ScriptEngine by idleEngine {
            override fun dispatch(type: String, payload: String?, budgetMillis: Long): String? {
                busy.countDown()
                go.await()
                return null
            }

            override fun close() {
                whileClosing = board.running()
            }
        }
        // Android 的线程池一关就取消所有排着队的，电脑上的 Java 会把到点的做完
        val executor = object : ScheduledThreadPoolExecutor(1) {
            override fun shutdown() {
                queue.clear()
                super.shutdown()
            }
        }
        val isolate = ModIsolate(IsolateBoot("{}", listOf(IsolateScript("a.js", ""))), RecordingInbox(), watchdog, { engine }, executor = executor)
        marks.seat(isolate, board.slotOf("a.b"))
        isolate.start()
        assertTrue(busy.await(10, TimeUnit.SECONDS))
        isolate.stop {
            marks.leave(isolate)
            gone.countDown()
        }
        assertEquals("it was only asked to stop", setOf("a.b"), board.running())
        go.countDown()
        assertTrue(gone.await(10, TimeUnit.SECONDS))
        assertEquals("giving the engine back is its work too", setOf("a.b"), whileClosing)
        assertTrue("the thread is given back as well", executor.awaitTermination(10, TimeUnit.SECONDS))
        isolate.deliver("late", null)
        assertTrue(board.running().isEmpty())
    }

    private fun isolate(watchdog: TurnWatchdog) = ModIsolate(IsolateBoot("{}", emptyList()), RecordingInbox(), watchdog, { idleEngine })
}
