package moe.ouom.neriplayer.mod.page

import java.io.File
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import moe.ouom.neriplayer.mod.store.ModFile
import moe.ouom.neriplayer.mod.store.ModStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PageFramesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store by lazy { ModStore(folder.root) }

    @After
    fun tearDown() = scope.cancel()

    private fun frames(page: String = "1/zh/home/{}", account: () -> String = { "me" }) =
        PageFrames(store, "a.b", account, scope) { page }.also(PageFrames::begin)

    private fun content(blocks: String): JsonObject = Json.parseToJsonElement("""{"title":"首页","blocks":$blocks}""").jsonObject

    /** 存盘要等它安静一会儿 */
    private suspend fun saved(): JsonObject = withTimeout(10.seconds) {
        while (store.readObject("a.b", ModFile.Home).isEmpty()) delay(20)
        store.readObject("a.b", ModFile.Home)
    }

    @Test
    fun theLastLookComesBackWithoutItsFunctions() = runBlocking {
        val tap = BlockFields.handler(7)
        val frames = frames()
        frames.keep(content("""[{"type":"button","title":"旧的"}]"""))
        frames.keep(content("""[{"type":"button","title":"播放","onClick":$tap},{"type":"list","items":[{"title":"晴天","onClick":$tap}]}]"""))
        assertTrue("only the last of several looks is written", "播放" in saved().toString())
        val (button, list) = checkNotNull(frames().read()).getValue("blocks").jsonArray.map { it.jsonObject }
        val runs = listOf(button, list.getValue("items").jsonArray.single().jsonObject).map { BlockFields.handlerOf(it.getValue("onClick")) }
        assertTrue("numbers a script never uses: $runs", runs.all { it != null && it < 0 })
        assertEquals("each its own, one ring must not turn on both", 2, runs.toSet().size)
        assertEquals("首页", frames().read()?.get("title")?.jsonPrimitive?.content)
    }

    @Test
    fun anotherVersionLanguageOrPageStartsEmpty() = runBlocking {
        assertNull(frames().read())
        frames().keep(content("[]"))
        saved()
        assertNotNull(frames().read())
        assertNull(frames("2/zh/home/{}").read())
        File(folder.root, "a.b").walkTopDown().filter(File::isFile).forEach { it.writeText("{ broken") }
        assertNull("a damaged file is no reason to fail", frames().read())
    }

    /** 载入到一半换了账号，迟到的内容不能算到新的头上 */
    @Test
    fun aPageStartedForOneAccountStaysWithIt() = runBlocking {
        var account = "me"
        val late = frames { account }
        account = "you"
        late.keep(content("[]"))
        delay(1.5.seconds)
        assertNull(frames { "me" }.read())
        val mine = frames { account }.also { it.read() }
        mine.keep(content("[]"))
        saved()
        late.keep(content("""[{"type":"text","text":"late"}]"""))
        delay(1.5.seconds)
        assertEquals("what the new account sees is not replaced", "[]", frames { "you" }.read()?.get("blocks").toString())
    }

    @Test
    fun onlyTheFirstScreenIsKeptAndNothingHuge() = runBlocking {
        frames().keep(content(List(40) { """{"type":"text","text":"$it"}""" }.toString()))
        assertEquals(16, (saved().getValue("blocks") as JsonArray).size)
        frames().keep(content("""[{"type":"text","text":"${"长".repeat(210_000)}"}]"""))
        withTimeout(10.seconds) { while (store.readObject("a.b", ModFile.Home).isNotEmpty()) delay(20) }
        assertNull(frames().read())
    }
}
