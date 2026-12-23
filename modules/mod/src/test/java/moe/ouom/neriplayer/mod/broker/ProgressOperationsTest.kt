package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.FakeServices
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.dialog.ModDialogReader
import moe.ouom.neriplayer.mod.dialog.ModProgressStep
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 进度弹窗在每一种情况下都会自己收走 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProgressOperationsTest {
    private val services = FakeServices()
    private val mod = ModManifestParser.parse(neri("", "permission ui.dialog"))
        .let { InstalledMod(it, "", enabled = true, grants = it.permissions.toSet()) }

    private class Bench(val attention: ModAttention, val operations: Map<String, Operation>)

    private fun TestScope.bench(): Bench {
        val now = { testScheduler.currentTime }
        val attention = ModAttention(now)
        return Bench(attention, ProgressOperations(services.screen, attention, ModDialogReader { emptyList() }, now).all)
    }

    private suspend fun Bench.send(operation: String, input: String): JsonElement =
        operations.getValue(operation).run(mod, Json.parseToJsonElement(input))

    /** 用户点了一下，动作一直运行到 [done] */
    private fun TestScope.tapped(bench: Bench, done: CompletableDeferred<Unit>) =
        backgroundScope.launch { bench.attention.during(mod.id, ModTrigger.Tap) { done.await() } }.also { runCurrent() }

    private fun TestScope.open(bench: Bench, input: String = """{"title":"忙"}"""): Deferred<JsonElement> =
        backgroundScope.async { bench.send("ui.progress", input) }.also { runCurrent() }

    private val shown get() = services.progress.value

    @Test
    fun itMovesUntilTheUserCancels() = runTest {
        val bench = bench()
        tapped(bench, CompletableDeferred())
        val opened = open(bench)
        assertEquals("忙" to ModProgressStep(null, ""), shown?.let { it.title to it.step.value })
        val began = testScheduler.currentTime
        assertEquals(JsonPrimitive(true), bench.send("ui.progress.update", """{"value":0.5,"message":"一半"}"""))
        assertEquals("the answer waits, so a script cannot flood the app", 80L, testScheduler.currentTime - began)
        assertEquals(ModProgressStep(0.5f, "一半"), shown?.step?.value)
        services.cancel()
        runCurrent()
        assertEquals(JsonPrimitive("cancelled"), opened.await())
        assertNull(shown)
        assertEquals(JsonPrimitive(false), bench.send("ui.progress.update", """{"value":0.6}"""))
        assertThrows("cancelling ends the turn", IOException::class.java) { bench.attention.require(mod.id, silent = false) }
        Unit
    }

    @Test
    fun itClosesWhenTheTappedActionIsOver() = runTest {
        val bench = bench()
        val done = CompletableDeferred<Unit>()
        tapped(bench, done)
        val opened = open(bench)
        done.complete(Unit)
        advanceTimeBy(501L)
        assertEquals(JsonPrimitive("closed"), opened.await())
        assertNull(shown)
        bench.attention.require(mod.id, silent = false)
        val late = runCatching { bench.send("ui.progress", """{"title":"又来"}""") }.exceptionOrNull()
        assertTrue(late?.message, late is IOException && "return or await the work" in late.message.orEmpty())
    }

    @Test
    fun itClosesWhenNobodyUpdatesIt() = runTest {
        val bench = bench()
        tapped(bench, CompletableDeferred())
        val opened = open(bench)
        advanceTimeBy(50_000L)
        bench.send("ui.progress.update", """{"message":"还在"}""")
        advanceTimeBy(50_000L)
        assertEquals("还在", shown?.step?.value?.message)
        advanceTimeBy(11_000L)
        assertNull(shown)
        assertEquals(JsonPrimitive("closed"), opened.await())
    }

    @Test
    fun aNewOneReplacesTheOldOne() = runTest {
        val bench = bench()
        tapped(bench, CompletableDeferred())
        val first = open(bench)
        val second = open(bench, """{"title":"第二件事"}""")
        assertEquals(JsonPrimitive("closed"), first.await())
        assertEquals("第二件事", shown?.title)
        second.cancel()
        runCurrent()
        assertNull("taking back the request closes it", shown)
    }

    @Test
    fun itNeedsATap() {
        val late = assertThrows(IOException::class.java) { runTest { bench().send("ui.progress", """{"title":"忙"}""") } }
        assertTrue(late.message, "right after the user tapped" in late.message.orEmpty())
        runBlocking { assertNull(shown) }
    }

    /** 换成新的弹窗以后，旧的那次晚到的更新不能写进去 */
    @Test
    fun anUpdateReachesOnlyItsOwnDialog() = runTest {
        val bench = bench()
        tapped(bench, CompletableDeferred())
        open(bench, """{"title":"一","handle":"1"}""")
        open(bench, """{"title":"二","handle":"2"}""")
        assertEquals(JsonPrimitive(false), bench.send("ui.progress.update", """{"message":"旧的","handle":"1"}"""))
        assertEquals("二" to "", shown?.let { it.title to it.step.value.message })
        assertEquals(JsonPrimitive(true), bench.send("ui.progress.update", """{"message":"新的","handle":"2"}"""))
        assertEquals("新的", shown?.step?.value?.message)
    }

    /** 没有人点过，进度就不该盖住用户正在看的东西，脚本照常做完 */
    @Test
    fun aRunStartedByAnAiToolShowsNothing() = runTest {
        val bench = bench()
        bench.attention.during(mod.id, ModTrigger.Tap) { }
        val done = CompletableDeferred<Unit>()
        backgroundScope.launch { bench.attention.during(mod.id, ModTrigger.Trial) { done.await() } }
        runCurrent()
        val opened = open(bench)
        assertNull(shown)
        assertEquals("the script goes on", JsonPrimitive(true), bench.send("ui.progress.update", """{"value":0.5}"""))
        done.complete(Unit)
        advanceTimeBy(501L)
        assertEquals(JsonPrimitive("closed"), opened.await())
    }
}
