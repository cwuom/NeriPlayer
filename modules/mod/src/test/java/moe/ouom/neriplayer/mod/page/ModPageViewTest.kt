package moe.ouom.neriplayer.mod.page

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.broker.ModTrigger
import moe.ouom.neriplayer.mod.consent.ModCaller
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Test

/** 脚本还没启动好的那一会儿，由测试决定它什么时候好 */
class ModPageViewTest {
    private val started = CompletableDeferred<Unit>()
    private val told = mutableListOf<String>()
    private var failure: IOException? = null
    private var installed: InstalledMod? = null

    /** 读一行歌要先等它 */
    private var reading: CompletableDeferred<Unit>? = null

    private val host = object : PageHost {
        override fun find(modId: String): InstalledMod? = installed

        override suspend fun call(
            modId: String, name: String, value: JsonElement, timeoutMillis: Long, caller: ModCaller?, ownRequests: Boolean
        ): JsonElement {
            started.await()
            failure?.let { throw it }
            return JsonNull
        }

        override fun tell(modId: String, name: String, value: JsonElement) {
            if (started.isCompleted) told += "$name ${(value as JsonObject)["shown"]}"
        }

        override fun isRunning(modId: String) = started.isCompleted
        override suspend fun songs(modId: String, values: List<JsonElement>): List<SongItem> {
            reading?.await()
            return emptyList()
        }
        override suspend fun during(modId: String, trigger: ModTrigger, action: suspend () -> JsonElement) = action()
        override fun log(modId: String, message: String) = Unit
        override fun open(modId: String, target: ModPageTarget) = Unit
    }

    private val view = ModPageView("a.b", "home", JsonObject(emptyMap()), "Home", 1L, host, ModTrigger.Tap) {}

    @Test
    fun aPageHiddenWhileTheScriptStartsIsToldAfterwards() = runTest {
        val loading = async(start = CoroutineStart.UNDISPATCHED) { view.load() }
        view.setShown(false)
        assertEquals("nobody is there to hear it", emptyList<String>(), told)
        started.complete(Unit)
        loading.await()
        assertEquals(listOf("page.shown false"), told)
        view.setShown(true)
        assertEquals("page.shown true", told.last())
    }

    @Test
    fun aPageThatIsSeenOrFailedIsNotLeftGuessing() = runTest {
        started.complete(Unit)
        view.load()
        assertEquals("a new page already thinks that it is seen", emptyList<String>(), told)
        view.setShown(false)
        failure = IOException("offline")
        view.load()
        assertEquals("its timers may have been set before it failed", listOf("page.shown false", "page.shown false"), told)
    }

    /** 换了账号以后，载入失败的页面上也不能还是上一个账号的东西 */
    @Test
    fun anotherAccountNeverSeesWhatWasThere() = runTest {
        started.complete(Unit)
        installed = InstalledMod(ModManifest("a.b", ModKind.Neri, "Demo"), "1", enabled = true, grants = emptySet())
        view.show(Json.parseToJsonElement("""{"revision":3,"title":"A","blocks":[{"type":"text","text":"mine"}]}""") as JsonObject)
        failure = IOException("offline")
        view.renew()
        assertEquals("the same account keeps the page", 1, view.state.value.blocks.size)
        view.renew(emptied = true)
        val state = view.state.value
        assertEquals(emptyList<ModBlock>(), state.blocks)
        assertEquals("offline", state.error?.message)
        assertEquals("what an earlier load still sends stays older", 3L, state.revision)
        assertEquals("A", state.title)
    }

    /** 改动排队的时候整页换过了，同一个编号已经是另一页的东西 */
    @Test
    fun aChangeMeantForTheOldPageIsDropped() = runTest {
        installed = InstalledMod(ModManifest("a.b", ModKind.Neri, "Demo"), "1", enabled = true, grants = emptySet())
        fun page(revision: Int, vararg blocks: String) =
            Json.parseToJsonElement("""{"revision":$revision,"title":"A","blocks":[${blocks.joinToString()}]}""") as JsonObject
        val text = """{"type":"text","id":"words","text":"%s"}"""
        view.show(page(1, """{"type":"songs","id":"songs","items":[]}""", text.format("one")))
        val slow = CompletableDeferred<Unit>().also { reading = it }
        val changes = """[{"id":"songs","change":{"items":[{"id":1}]}},{"id":"words","change":{"text":"late"}}]"""
        val updating = launch(start = CoroutineStart.UNDISPATCHED) {
            view.update(Json.parseToJsonElement("""{"revision":1,"blocks":$changes}""") as JsonObject)
        }
        val next = launch(start = CoroutineStart.UNDISPATCHED) { view.show(page(2, text.format("two"))) }
        slow.complete(Unit)
        listOf(updating, next).joinAll()
        assertEquals("two", (view.state.value.blocks.single() as TextBlock).text)
    }
}
