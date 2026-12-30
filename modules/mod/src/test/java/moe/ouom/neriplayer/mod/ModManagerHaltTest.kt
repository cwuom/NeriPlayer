package moe.ouom.neriplayer.mod

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonNull
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.broker.data.ModRehearsal
import moe.ouom.neriplayer.mod.engine.ScriptFailure
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.runtime.ModStoppedException
import moe.ouom.neriplayer.mod.sandbox.IsolateBoot
import moe.ouom.neriplayer.mod.sandbox.IsolateOutbox
import moe.ouom.neriplayer.mod.sandbox.Sandbox
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModHalt
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 停用以后还会不会再被启动。脚本由测试扮演，平时从不回答 */
class ModManagerHaltTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val started = CopyOnWriteArrayList<Pair<String, IsolateOutbox>>()
    private val asked = Channel<Unit>(Channel.UNLIMITED)

    @Volatile
    private var answers = false

    private val sandbox = object : Sandbox {
        override fun start(modId: String, boot: IsolateBoot, inbox: IsolateOutbox) {
            started += modId to inbox
            inbox.message("ready", "{}")
        }

        override fun deliver(modId: String, type: String, payload: String?) {
            if (type != "invoke") return
            asked.trySend(Unit)
            if (answers) started.last().second.message("reply", """{"id":1,"ok":true}""")
        }

        override fun stop(modId: String) = Unit
        override fun close() = Unit
    }

    private fun manager(bundle: BundledMods = ModTestHarness.NoBundle) = ModManager(
        ModEnvironment(
            directory = folder.root, scope = scope, httpClient = OkHttpClient(), services = FakeServices().all, vault = MemoryVault(),
            appVersion = "test", language = { "zh" }, readRuntimeScript = { "" }, bundle = bundle, connector = { sandbox }, now = { 0L }
        )
    ).apply { load() }

    private suspend fun ModManager.install(script: String): InstalledMod =
        inspect(script).let { install(it, it.manifest.requestedPermissions) }

    private suspend fun waitUntilAsked() = withTimeout(10_000) { asked.receive() }

    /** 正在写的文件要等它写完，不然临时目录删掉以后又冒出来 */
    @After
    fun tearDown() {
        scope.cancel()
        runBlocking { withTimeoutOrNull(5_000) { scope.coroutineContext.job.join() } }
    }

    /** 试运行要等平时的那一次先做完。等着的时候那一次第三次出错，模组被停用了，轮到试运行时不能又把它启动起来 */
    @Test
    fun whoeverWasWaitingDoesNotStartAModThatWasTurnedOffMeanwhile() = runBlocking {
        val manager = manager()
        manager.install(neri("", "permission ui.menu", "permission history.read"))
        suspend fun use() = runCatching { manager.call(ID, "menu.go", JsonNull, ModPermission.Menu) }.exceptionOrNull()
        repeat(2) {
            val using = async(start = CoroutineStart.UNDISPATCHED) { use() }
            waitUntilAsked()
            started.last().second.fault(ScriptFailure.Interrupted, "over the time budget")
            assertEquals("over the time budget", using.await()?.message)
        }
        val using = async(start = CoroutineStart.UNDISPATCHED) { use() }
        waitUntilAsked()
        // 不经过调度，回到这里时它已经问过模组还开着没有，正在排队
        val trying = async(start = CoroutineStart.UNDISPATCHED) { withContext(ModRehearsal) { use() } }
        val starts = started.size
        // 又启动起来的话会马上答上，不用等到超时才看得出来
        answers = true
        started.last().second.fault(ScriptFailure.Interrupted, "over the time budget")
        using.await()
        assertEquals(ModHalt.Faulty, manager.find(ID)?.halt)
        val refused = withTimeout(10_000) { trying.await() }
        assertEquals("nothing ran after it was turned off", starts, started.size)
        assertTrue("$refused", refused is ModStoppedException)
    }

    /** 总开关关着时打开其中一个洛雪脚本，照样运行一次，它一启动就出错的话马上看得到 */
    @Test
    fun aScriptIsTriedOutEvenWhileItsHostIsOff() = runBlocking {
        val manager = manager(BundledMods("1", listOf(BundledMods.LX_HOST)) { HostEngine.runtimeScript("bundled/$it.js") })
        val script = manager.install("/**\n * @name Demo\n * @version 1\n */\nlx.on()").id
        manager.setEnabled(BundledMods.LX_HOST, false)
        manager.setEnabled(script, false)
        started.clear()
        manager.setEnabled(script, true)
        assertFalse(checkNotNull(manager.find(script)).running)
        assertEquals(listOf(script), started.map { it.first })
    }
}
