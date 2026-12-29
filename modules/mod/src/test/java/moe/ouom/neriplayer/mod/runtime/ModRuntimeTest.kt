package moe.ouom.neriplayer.mod.runtime

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import moe.ouom.neriplayer.mod.broker.MAX_CONCURRENT_REQUESTS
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
import moe.ouom.neriplayer.mod.sandbox.SandboxConnector
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModStore
import moe.ouom.neriplayer.mod.trace.ModTraces
import moe.ouom.neriplayer.mod.trace.TraceFile
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    private var saves = 0

    /** 已经得到回答的请求，按得到回答的先后。被停掉和被拒绝的也算 */
    private val settled = mutableListOf<Int>()

    private val sandbox = object : Sandbox {
        override fun start(modId: String, boot: IsolateBoot, inbox: IsolateOutbox) {
            outboxes += inbox
            inbox.message("ready", "{}")
        }

        override fun deliver(modId: String, type: String, payload: String?) {
            sent += "${outboxes.size}:$type"
            val id = (Json.parseToJsonElement(payload.orEmpty()) as JsonObject)["id"]
            if (type == "settle") settled += (id as JsonPrimitive).content.toInt()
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

    private fun TestScope.runtime(connector: SandboxConnector = SandboxConnector { sandbox }): ModRuntime {
        val mod = InstalledMod(ModManifest(id = MOD, name = MOD, version = "1", kind = ModKind.Neri), sha256 = "", enabled = true)
        val read = Operation(null) { _, _ ->
            reads += currentCoroutineContext()[ModRehearsal] != null
            JsonNull
        }
        val operations = mapOf(
            "history" to read,
            "slow" to Operation(null) { _, _ -> slow.await() },
            ModTraces.FETCH to Operation(null) { _, _ -> slow.await() },
            "storage.set" to Operation(null) { _, _ -> JsonNull.also { saves++ } }
        )
        return ModRuntime(
            backgroundScope, connector,
            ModBroker({ mod }, ModHttp(OkHttpClient(), LocalConnections { false }), data, listOf(operations)),
            events, ModTraces(TraceFile(ModStore(folder.root)) { false }, backgroundScope, { mod }, { null }, { 0L }),
            loadBoot = { if (bootable) IsolateBoot("{}", emptyList()) else throw IOException("no script") },
            idleMillis = { 10 * MINUTE }, readsHistory = { personal }, now = { currentTime }
        )
    }

    /** 回答是第几次启动给出的 */
    private suspend fun ModRuntime.use(modId: String = MOD): Int =
        (invoke(modId, "menu.go", JsonNull, 10 * MINUTE) as JsonPrimitive).content.toInt()
    private suspend fun ModRuntime.trial(): Int = withContext(ModRehearsal) { use() }

    /** 不等谁来叫，脚本自己提出一个请求，就像定时器到了时间 */
    private fun TestScope.request(start: Int, id: Int, operation: String = "history", call: Int? = null) {
        outboxes[start - 1].message("request", """{"id":$id,"operation":"$operation","call":$call}""")
        runCurrent()
    }

    /** 联网的请求，服务器一直没有回音 */
    private fun TestScope.fetch(id: Int, call: Int) = request(start = 1, id = id, operation = ModTraces.FETCH, call = call)

    /** 还没有答完的一次调用，编号从 1 开始往后数 */
    private fun TestScope.ask(runtime: ModRuntime) =
        async(start = CoroutineStart.UNDISPATCHED) { runtime.invoke(MOD, "source.url", JsonNull, 10 * MINUTE) }

    @Test
    fun everyCheckStopsBeforeTheNextWithoutRetiringThePlayingMod() = runTest {
        val checks = mutableListOf<IsolateOutbox>()
        var connections = 0
        val shared = object : Sandbox by sandbox {
            override fun start(modId: String, boot: IsolateBoot, inbox: IsolateOutbox) {
                if (boot.checksOnly) checks += inbox else sandbox.start(modId, boot, inbox)
            }
        }
        val runtime = runtime {
            connections++
            shared
        }
        val boot = IsolateBoot("", emptyList())
        assertEquals(1, runtime.use())

        val good = async(start = CoroutineStart.UNDISPATCHED) { runtime.check(boot) }
        checks.single().message("checked", null)
        assertNull(good.await())
        assertEquals(listOf("check"), stopped)

        val bad = async(start = CoroutineStart.UNDISPATCHED) { runtime.check(boot) }
        checks.last().fault(ScriptFailure.Script, "invalid")
        assertEquals("invalid", bad.await())
        assertEquals(2, stopped.size)

        val cancelled = async(start = CoroutineStart.UNDISPATCHED) { runtime.check(boot) }
        val next = async(start = CoroutineStart.UNDISPATCHED) { runtime.check(boot) }
        assertEquals(3, checks.size)
        cancelled.cancelAndJoin()
        assertEquals(3, stopped.size)
        checks[2].fault(ScriptFailure.Script, "late")
        assertNull(next.await())
        assertEquals(4, checks.size)
        assertEquals(List(4) { "check" }, stopped)
        assertEquals(1, runtime.use())
        assertEquals(1, connections)
    }

    @Test
    fun failedCheckStartStillStopsTheInstanceAndKeepsOnlyTheConnectionWarm() = runTest {
        var closed = 0
        val broken = object : Sandbox by sandbox {
            override fun start(modId: String, boot: IsolateBoot, inbox: IsolateOutbox) {
                throw IOException("start failed")
            }

            override fun close() { closed++ }
        }
        val runtime = runtime { broken }
        val failure = runCatching { runtime.check(IsolateBoot("", emptyList())) }.exceptionOrNull()
        assertEquals("start failed", failure?.message)
        assertEquals(listOf("check"), stopped)
        advanceTimeBy(MINUTE - 1)
        assertEquals(0, closed)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, closed)
    }

    @Test
    fun aDisconnectedCheckCannotStopAnythingOnTheReplacementSandbox() = runTest {
        lateinit var disconnect: (Set<String>) -> Unit
        lateinit var check: IsolateOutbox
        val oldStops = mutableListOf<String>()
        val old = object : Sandbox by sandbox {
            override fun start(modId: String, boot: IsolateBoot, inbox: IsolateOutbox) { check = inbox }
            override fun stop(modId: String) {
                oldStops += modId
                throw IOException("disconnected")
            }
        }
        var first = true
        val runtime = runtime { died ->
            disconnect = died
            if (first) old.also { first = false } else sandbox
        }
        val checking = async(start = CoroutineStart.UNDISPATCHED) { runtime.check(IsolateBoot("", emptyList())) }
        disconnect(emptySet())
        runCurrent()
        assertEquals(1, runtime.use())
        check.message("checked", null)

        assertNull(checking.await())
        assertEquals(listOf("check"), oldStops)
        assertTrue(stopped.isEmpty())
        assertEquals(1, runtime.use())
    }

    /**
     * 正等着回答的人不经过调度，收到“进程没了”的那一刻就接着往下走，正好落在收拾到一半的时候。
     * 这时再叫，不管叫的是哪一个模组，都要由新的进程来回答
     */
    @Test
    fun whoeverHearsThatTheProcessDiedIsAnsweredByTheNextOne() = runTest {
        for ((waitingFor, callsNext) in listOf(MOD to MOD, MOD to OTHER, OTHER to MOD)) {
            val died = mutableListOf<(Set<String>) -> Unit>()
            outboxes.clear()
            problems.clear()
            val runtime = runtime { onDied -> sandbox.also { died += onDied } }
            answers = true
            assertEquals(listOf(1, 2), listOf(runtime.use(MOD), runtime.use(OTHER)))
            answers = false
            var knownByThen = emptyList<String>()
            val waiting = async(UnconfinedTestDispatcher(testScheduler)) {
                val told = runCatching { runtime.use(waitingFor) }.exceptionOrNull()
                knownByThen = problems.toList()
                answers = true
                told?.message to runtime.use(callsNext)
            }
            died.single()(setOf(waitingFor))
            assertEquals("$waitingFor, then $callsNext", "mod sandbox died" to 3, waiting.await())
            assertEquals("in a new process", 2, died.size)
            // 崩溃的次数多了会停用它。记得比这晚，马上又来叫的就会抢先把它启动起来
            assertEquals("blamed before anyone hears of it", listOf(CRASHED), knownByThen)
        }
    }

    /**
     * 卡死的脚本只能连同整个进程一起结束，说是谁卡住的那一刻，别的模组也还挂在这个马上要没的进程上。
     * 等它的人一知道就去叫下一个，叫到的必须是新的进程
     */
    @Test
    fun whoeverHearsThatAModIsStuckIsAnsweredByTheNextProcess() = runTest {
        val died = mutableListOf<(Set<String>) -> Unit>()
        val runtime = runtime { onDied -> sandbox.also { died += onDied } }
        assertEquals(listOf(1, 2), listOf(runtime.use(MOD), runtime.use(OTHER)))
        answers = false
        var knownByThen = emptyList<String>()
        val waiting = async(UnconfinedTestDispatcher(testScheduler)) {
            val told = runCatching { runtime.use(MOD) }.exceptionOrNull()
            knownByThen = problems.toList()
            answers = true
            told?.message to runtime.use(OTHER)
        }
        outboxes.first().fault(ScriptFailure.Crashed, STUCK)
        died.single()(emptySet())
        assertEquals(STUCK to 3, waiting.await())
        assertEquals("in a new process", 2, died.size)
        assertEquals("blamed once, before anyone hears of it", listOf(STUCK) to listOf(STUCK), knownByThen to problems)
    }

    /** 一启动就卡死的，等它启动的人要能看出是它自己的错，刚装上时才会停用它 */
    @Test
    fun aModThatGetsStuckWhileStartingIsToBlameForIt() = runTest {
        val runtime = runtime {
            object : Sandbox by sandbox {
                override fun start(modId: String, boot: IsolateBoot, inbox: IsolateOutbox) { outboxes += inbox }
            }
        }
        val starting = async(start = CoroutineStart.UNDISPATCHED) { runCatching { runtime.start(MOD) }.exceptionOrNull() }
        outboxes.single().fault(ScriptFailure.Crashed, STUCK)
        val failure = starting.await()
        assertEquals(STUCK, (failure as? ModCallException)?.message)
        assertTrue(runtime.activeModIds.isEmpty())
    }

    /** 代码没能交过去的，对面不知道有它，永远不会说自己启动好了 */
    @Test
    fun aModThatCouldNotBeHandedOverIsNotWaitedFor() = runTest {
        lateinit var runtime: ModRuntime
        lateinit var waiting: Deferred<Throwable?>
        var broken = true
        var closed = 0
        val flaky = object : Sandbox by sandbox {
            override fun start(modId: String, boot: IsolateBoot, inbox: IsolateOutbox) {
                if (!broken) return sandbox.start(modId, boot, inbox)
                // 这时来的人看到它正在启动，等的就是它
                waiting = async(start = CoroutineStart.UNDISPATCHED) { runCatching { runtime.use() }.exceptionOrNull() }
                error("no memory")
            }

            override fun close() { closed++ }
        }
        runtime = runtime { flaky }
        val told = listOf(runCatching { runtime.use() }.exceptionOrNull(), waiting.await())
        assertEquals(List(2) { "mod could not be started: no memory" }, told.map { it?.message })
        assertTrue("callers only expect this kind", told.all { it is IOException })
        assertEquals("nobody had to wait", 0L, currentTime)
        assertTrue(runtime.activeModIds.isEmpty())
        advanceTimeBy(MINUTE)
        assertEquals("the process is not kept for nothing", 1, closed)
        broken = false
        assertEquals("the next use tries once more", 1, runtime.use())
        assertEquals(MINUTE, currentTime)
    }

    /** 消息排队等着处理的时候，那个进程已经没人用、换成新的了。这时才轮到它，不能把新的一起收走，也不能把事情算到新代码头上 */
    @Test
    fun lateNewsOfADeadProcessLeavesTheNextOneAlone() = runTest {
        val died = mutableListOf<(Set<String>) -> Unit>()
        var closed = 0
        val runtime = runtime { onDied ->
            died += onDied
            object : Sandbox by sandbox {
                override fun close() { closed++ }
            }
        }
        assertEquals(1, runtime.use())
        died.single()(setOf(MOD))
        runtime.stop(MOD, "updating")
        assertEquals(2, runtime.use())
        runCurrent()
        assertEquals("still the same one", 2, runtime.use())
        assertEquals("only the dead one is given up", 1, closed)

        // 三件事依次排在同一把锁后面：关掉它，用另一个，处理旧进程的消息
        val held = CompletableDeferred<Unit>()
        val updating = async { runtime.replace(OTHER, {}) { held.await() } }
        val stopping = async { runtime.stop(MOD, "disabled") }
        val using = async { runtime.use(OTHER) }
        runCurrent()
        died.last()(setOf(MOD))
        runCurrent()
        held.complete(Unit)
        runCurrent()
        assertTrue(updating.isCompleted && stopping.isCompleted)
        assertEquals(3, using.await())
        assertEquals("still the same one", 3, runtime.use(OTHER))
        assertEquals(3 to 2, died.size to closed)
        assertEquals(emptyList<String>(), problems)
    }

    @Test
    fun aFailedConnectionDoesNotTakeTheNextOneWithIt() = runTest {
        var connections = 0
        val runtime = runtime { onDied ->
            if (++connections == 1) {
                onDied(emptySet())
                throw IOException("mod sandbox died")
            }
            sandbox
        }
        assertEquals("mod sandbox died", runCatching { runtime.use() }.exceptionOrNull()?.message)
        assertEquals(1, runtime.use())
        runCurrent()
        assertEquals("still the same one", 1, runtime.use())
        assertEquals(2, connections)
    }

    /** 断开的消息可能比连接本身先到，这个连接已经没用了，不能留着 */
    @Test
    fun aProcessThatDiedBeforeItWasHandedOverIsGivenUp() = runTest {
        var connections = 0
        val runtime = runtime { onDied ->
            if (++connections == 1) onDied(emptySet())
            sandbox
        }
        runtime.start(MOD)
        runCurrent()
        assertTrue(runtime.activeModIds.isEmpty())
        assertEquals(2, runtime.use())
        assertEquals(2, connections)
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

    /** 切歌时新的一首可能先提出请求，上一首的那次调用随后才结束。它剩下的请求没人等了，不能占满了让别的什么都做不成 */
    @Test
    fun aCallThatEndsAfterTheNextOneAskedStillGivesUpItsPlaces() = runTest {
        val runtime = runtime()
        answers = false
        val (left, page) = List(2) { ask(runtime) }
        repeat(2) { fetch(id = it + 1, call = 1) }
        repeat(MAX_CONCURRENT_REQUESTS - 2) { fetch(id = it + 3, call = 2) }
        fetch(id = 101, call = 2)
        assertEquals("everyone is still waiting, so the new one is turned away", listOf(101), settled)
        left.cancel()
        runCurrent()
        assertEquals("nobody needs the room yet", listOf(101), settled)
        repeat(3) { fetch(id = 102 + it, call = 2) }
        assertEquals("one is stopped for each new one, then there is nothing left to stop", listOf(101, 1, 2, 104), settled)
        page.cancel()
    }

    /**
     * 登录到期时只续一次，后面的歌等的是第一首发出去的那个请求。第一首切走以后不能把它停掉，不然正要听的这首也放不出来，
     * 哪怕页面上还有很多请求，这首歌自己也在读设置、发别的请求
     */
    @Test
    fun skippingASongLeavesTheSignInTheNextOneIsWaitingFor() = runTest {
        val runtime = runtime()
        answers = false
        val (skipped, next, page) = List(3) { ask(runtime) }
        fetch(id = 1, call = 1)
        repeat(MAX_CONCURRENT_REQUESTS - 2) { fetch(id = 2 + it, call = 3) }
        skipped.cancel()
        runCurrent()
        request(start = 1, id = 101, operation = "storage.set", call = 2)
        fetch(id = 102, call = 2)
        assertEquals("only what was saved has an answer", listOf(101), settled)
        listOf(next, page).forEach { it.cancel() }
    }

    /** 停下来一会儿再保存是常见的写法，这时发起它的那次调用早就答完了。别的请求再多再慢，这一次也要存进去 */
    @Test
    fun whatATimerSavesLaterIsSavedHoweverBusyTheModIs() = runTest {
        val runtime = runtime()
        assertEquals(1, runtime.use())
        answers = false
        val page = ask(runtime)
        repeat(MAX_CONCURRENT_REQUESTS - 1) { fetch(id = it + 1, call = 2) }
        request(start = 1, id = 101, operation = "storage.set", call = 1)
        fetch(id = 102, call = 1)
        assertEquals(1 to listOf(101), saves to settled)
        page.cancel()
    }

    /** 正在写的设置停在一半，用户的改动就没了 */
    @Test
    fun atTheLimitNothingThatIsBeingSavedIsStopped() = runTest {
        val runtime = runtime()
        answers = false
        val (left, page) = List(2) { ask(runtime) }
        request(start = 1, id = 1, operation = "slow", call = 1)
        repeat(MAX_CONCURRENT_REQUESTS - 1) { fetch(id = it + 2, call = 2) }
        left.cancel()
        runCurrent()
        fetch(id = 101, call = 2)
        assertEquals(listOf(101), settled)
        page.cancel()
    }

    private companion object {
        const val MOD = "com.example.test"
        const val OTHER = "com.example.other"
        const val CRASHED = "the script process crashed while this mod was running"
        const val STUCK = "script stopped responding"
        const val MINUTE = 60_000L
    }
}
