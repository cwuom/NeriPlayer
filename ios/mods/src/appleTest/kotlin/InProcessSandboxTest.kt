package moe.ouom.neriplayer.mod.sandbox

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.mod.engine.ScriptFailure

/** 安卓由系统隔开的部分在 iOS 上由应用自己负责，每一条都要有用例 */
class InProcessSandboxTest {
    private class Inbox : IsolateOutbox {
        val messages = CopyOnWriteArrayList<Pair<String, String?>>()
        val faults = CopyOnWriteArrayList<Pair<ScriptFailure, String>>()
        override fun message(method: String, payload: String?) { messages.add(method to payload) }
        override fun fault(failure: ScriptFailure, message: String) { faults.add(failure to message) }
    }

    private val sandbox = InProcessSandbox(hardLimitMillis = 300)

    @AfterTest
    fun close() = sandbox.close()

    /** `__neri_host` 是引擎给脚本的唯一出口，平时由 core.js 包一层 */
    private fun start(id: String, script: String): Inbox = Inbox().also { sandbox.start(id, IsolateBoot("{}", listOf(IsolateScript("test.js", script))), it) }

    private fun waitFor(what: String, condition: () -> Boolean) = runBlocking {
        val started = TimeSource.Monotonic.markNow()
        while (!condition()) {
            check(started.elapsedNow().inWholeSeconds < 20) { "timed out waiting for $what" }
            delay(5)
        }
    }

    @Test
    fun aScriptStuckInsideABuiltinIsPulledOutAndTheOthersGoOn() {
        val healthy = start("com.example.healthy", "__neri_dispatcher((type, payload) => { __neri_host('echo', payload) })")
        repeat(3) { round ->
            val stuck = start("com.example.stuck", "Array.prototype.indexOf.call({ length: 2 ** 53 - 1 }, 1)")
            waitFor("the report of round $round") { stuck.faults.isNotEmpty() }
            assertEquals(listOf(ScriptFailure.Interrupted to "script stopped responding"), stuck.faults.toList())
        }
        sandbox.deliver("com.example.healthy", "event", "still here")
        waitFor("the healthy mod") { healthy.messages.any { it == "echo" to "still here" } }
        assertTrue(healthy.faults.isEmpty())
    }

    @Test
    fun oversizedAndDeeplyNestedMessagesNeverReachTheApp() {
        val large = start("com.example.large", "__neri_host('data', 'x'.repeat(8 * 1024 * 1024 + 1)); __neri_host('data', 'after')")
        waitFor("the size limit") { large.faults.isNotEmpty() }
        val deep = start("com.example.deep", "__neri_host('data', '['.repeat(100000) + ']'.repeat(100000)); __neri_host('data', 'after')")
        waitFor("the depth limit") { deep.faults.isNotEmpty() }
        for (inbox in listOf(large, deep)) {
            assertEquals(ScriptFailure.OutOfMemory, inbox.faults.single().first)
            assertTrue(inbox.messages.none { it.first == "data" })
        }
        val quoted = start("com.example.quoted", """__neri_host('data', JSON.stringify('['.repeat(1000) + '"\\'))""")
        waitFor("brackets inside a text") { quoted.messages.any { it.first == "data" } }
    }

    @Test
    fun nothingArrivesFromAStoppedMod() {
        val inbox = start("com.example.late", "__neri_dispatcher((type, payload) => { for (;;) __neri_host('tick', null) })")
        sandbox.deliver("com.example.late", "event", null)
        waitFor("the first message") { inbox.messages.size > 3 }
        sandbox.stop("com.example.late")
        val seen = inbox.messages.size
        runBlocking { delay(100) }
        // 停止那一刻正在路上的一条还会到
        assertTrue(inbox.messages.size <= seen + 1)
        assertTrue(inbox.faults.isEmpty())
    }

    @Test
    fun memoryAndRecursionAreLimited() {
        val greedy = start("com.example.greedy", "const all = []; for (;;) all.push(new Uint8Array(1024 * 1024).fill(1))")
        waitFor("the memory limit") { greedy.faults.isNotEmpty() }
        assertEquals(ScriptFailure.OutOfMemory, greedy.faults.single().first)
        val recursive = start("com.example.recursive", "const dive = () => dive() + 1; try { dive() } catch (error) { __neri_host('caught', error.name) }")
        waitFor("the stack limit") { recursive.messages.any { it.first == "caught" } }
    }

    @Test
    fun manyModsRunAtTheSameTime() = runBlocking {
        val inboxes = (1..12).map { start("com.example.m$it", "let sum = 0; for (let i = 0; i < 200000; i++) sum += i % $it; __neri_host('done', String(sum))") }
        withTimeout(20_000) { while (inboxes.any { inbox -> inbox.messages.none { it.first == "done" } }) delay(5) }
        assertEquals(12, inboxes.map { inbox -> inbox.messages.first { it.first == "done" }.second }.toSet().size)
    }
}
