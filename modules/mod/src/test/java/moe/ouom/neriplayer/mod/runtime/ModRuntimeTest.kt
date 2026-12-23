package moe.ouom.neriplayer.mod.runtime

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.broker.LocalConnections
import moe.ouom.neriplayer.mod.broker.ModBroker
import moe.ouom.neriplayer.mod.broker.ModHttp
import moe.ouom.neriplayer.mod.broker.ModPrivateData
import moe.ouom.neriplayer.mod.broker.Operation
import moe.ouom.neriplayer.mod.broker.data.ModRehearsal
import moe.ouom.neriplayer.mod.engine.ScriptFailure
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.sandbox.IsolateBoot
import moe.ouom.neriplayer.mod.sandbox.IsolateOutbox
import moe.ouom.neriplayer.mod.sandbox.Sandbox
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModStore
import moe.ouom.neriplayer.mod.trace.ModTraces
import moe.ouom.neriplayer.mod.trace.TraceFile
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 试运行和平时各用各的会话。脚本由测试扮演，它随时可以提出请求，也可以不回答 */
@OptIn(ExperimentalCoroutinesApi::class)
class ModRuntimeTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val outboxes = mutableListOf<IsolateOutbox>()
    private val sent = mutableListOf<String>()
    private val stopped = mutableListOf<String>()
    private val problems = mutableListOf<String>()

    /** 每次读记录时，看到的是不是试运行 */
    private val reads = mutableListOf<Boolean>()
    private var personal = true
    private var answers = true
    private var bootable = true

    private val slow = CompletableDeferred<JsonElement>()

    private val sandbox = object : Sandbox {
        override fun start(modId: String, boot: IsolateBoot, inbox: IsolateOutbox) {
            outboxes += inbox
            inbox.message("ready", "{}")
        }

        override fun deliver(modId: String, type: String, payload: String?) {
            sent += "${outboxes.size}:$type"
            val id = (Json.parseToJsonElement(payload.orEmpty()) as JsonObject)["id"]
            if (type == "invoke" && answers) outboxes.last().message("reply", """{"id":$id,"ok":true,"value":${outboxes.size}}""")
        }

        override fun stop(modId: String) { stopped += modId }
        override fun close() = Unit
    }

    private val events = object : ModRuntimeEvents {
        override fun onContributions(modId: String, declared: JsonElement) = Unit
        override fun onUpdateNotice(modId: String, notice: JsonElement) = Unit
        override fun onLog(modId: String, level: Char, message: String) { problems += message }
        override fun onFault(modId: String, failure: ScriptFailure, message: String) { problems += message }
    }

    private val data = object : ModPrivateData {
        override fun read(modId: String) = JsonObject(emptyMap())
        override fun update(modId: String, change: (JsonObject) -> JsonObject) = Unit
    }

    private fun TestScope.runtime(): ModRuntime {
        val mod = InstalledMod(ModManifest(id = MOD, name = MOD, version = "1", kind = ModKind.Neri), sha256 = "", enabled = true)
        val read = Operation(null) { _, _ ->
            reads += currentCoroutineContext()[ModRehearsal] != null
            JsonNull
        }
        return ModRuntime(
            backgroundScope, { sandbox },
            ModBroker({ mod }, ModHttp(OkHttpClient(), LocalConnections { false }), data, listOf(mapOf("history" to read, "slow" to Operation(null) { _, _ -> slow.await() }))),
            events, ModTraces(TraceFile(ModStore(folder.root)) { false }, backgroundScope, { mod }, { null }, { 0L }),
            loadBoot = { if (bootable) IsolateBoot("{}", emptyList()) else throw IOException("no script") },
            idleMillis = { 10 * MINUTE }, readsHistory = { personal }, now = { currentTime }
        )
    }

    /** 回答是第几次启动给出的 */
    private suspend fun ModRuntime.use(): Int = (invoke(MOD, "menu.go", JsonNull, 10 * MINUTE) as JsonPrimitive).content.toInt()
    private suspend fun ModRuntime.trial(): Int = withContext(ModRehearsal) { use() }

    /** 不等谁来叫，脚本自己提出一个请求，就像定时器到了时间 */
    private fun TestScope.request(start: Int, id: Int, operation: String = "history") {
        outboxes[start - 1].message("request", """{"id":$id,"operation":"$operation"}""")
        runCurrent()
    }

    @Test
    fun whatATrialLeavesBehindOnlyEverGetsSamples() = runTest {
        val runtime = runtime()
        assertEquals(1, runtime.use())
        request(start = 1, id = 1)
        assertEquals("a trial starts the script again", 2, runtime.trial())
        request(start = 2, id = 1)
        assertEquals("the next trial goes on where it was", 2, runtime.trial())
        assertEquals("nothing of it is left once the user is back", 3, runtime.use())
        request(start = 2, id = 2)
        request(start = 3, id = 1)
        assertEquals("the script of the trial cannot ask for anything any more", listOf(false, true, false), reads)
        assertEquals(listOf(MOD, MOD), stopped)
    }

    @Test
    fun aModThatCannotReadTheHistoryIsNotStartedAgain() = runTest {
        personal = false
        val runtime = runtime()
        assertEquals(listOf(1, 1, 1), listOf(runtime.trial(), runtime.use(), runtime.trial()))
        advanceTimeBy(5 * MINUTE)
        assertEquals("it did not count as a trial either", emptyList<String>(), stopped)
    }

    /** 模组可能一直靠定时器更新画面，没有人再叫它，也要自己换回来 */
    @Test
    fun aWhileAfterTheTrialTheNormalScriptIsBack() = runTest {
        val runtime = runtime()
        runtime.use()
        runtime.trial()
        advanceTimeBy(MINUTE / 2)
        request(start = 2, id = 1)
        advanceTimeBy(2 * MINUTE)
        request(start = 3, id = 1)
        assertEquals(listOf(true, false), reads)
        assertEquals(3, runtime.use())
    }

    @Test
    fun aModThatWasNotRunningIsOnlyStopped() = runTest {
        val runtime = runtime()
        runtime.trial()
        advanceTimeBy(2 * MINUTE)
        assertEquals(1 to listOf(MOD), outboxes.size to stopped)
        assertTrue(runtime.activeModIds.isEmpty())
    }

    @Test
    fun aScriptThatCannotBeStartedAgainIsReported() = runTest {
        val runtime = runtime()
        runtime.use()
        runtime.trial()
        bootable = false
        advanceTimeBy(2 * MINUTE)
        assertEquals(listOf("could not start again after a trial run: no script"), problems)
        bootable = true
        assertEquals("the next use tries once more", 3, runtime.use())
    }

    /** 用户正开着它的弹窗，不能为了试运行把那边停掉 */
    @Test
    fun aTrialWaitsForTheUserAndGivesUpAfterAWhile() = runTest {
        val runtime = runtime()
        answers = false
        val using = async(start = CoroutineStart.UNDISPATCHED) { runtime.use() }
        val refused = async { runCatching { runtime.trial() }.exceptionOrNull() }
        assertEquals("the mod is in use right now, try again when it is done", refused.await()?.message)
        val patient = async { runtime.trial() }
        advanceTimeBy(1_000)
        answers = true
        outboxes.single().message("reply", """{"id":1,"ok":true,"value":1}""")
        assertEquals(1 to 2, using.await() to patient.await())
    }

    /** 收到通知以后去取的东西没有人在等，但也是它正在做的事 */
    @Test
    fun aTrialDoesNotCutOffWhatTheModDoesByItself() = runTest {
        val runtime = runtime()
        runtime.use()
        request(start = 1, id = 1, operation = "slow")
        val refused = runCatching { runtime.trial() }.exceptionOrNull()
        assertEquals("the mod is in use right now, try again when it is done", refused?.message)
        assertEquals(emptyList<String>(), stopped)
        slow.complete(JsonNull)
        runCurrent()
        assertEquals("the answer still arrives", "1:settle", sent.last())
        assertEquals(2, runtime.trial())
    }

    @Test
    fun whatHappensDuringATrialGetsSamplesToo() = runTest {
        val runtime = runtime()
        answers = false
        val trying = async(start = CoroutineStart.UNDISPATCHED) { runtime.trial() }
        runtime.emit(MOD, "player.track", JsonNull)
        request(start = 1, id = 1)
        assertEquals(listOf("1:invoke", "1:event", "1:settle"), sent)
        assertEquals(listOf(true), reads)
        outboxes.single().message("reply", """{"id":1,"ok":true,"value":1}""")
        trying.await()
        runtime.emit(MOD, "player.track", JsonNull)
        assertEquals("afterwards it is a normal use again", listOf("2:event"), sent.drop(3))
    }

    private companion object {
        const val MOD = "com.example.test"
        const val MINUTE = 60_000L
    }
}
