package moe.ouom.neriplayer.mod.examples

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.broker.ModSnackbarEnd
import moe.ouom.neriplayer.mod.page.SelectBlock
import moe.ouom.neriplayer.mod.page.TextBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 弹窗里的内容块和提示条的示例，像用户那样点一遍 */
class PromptExamplesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val id = "com.example.add-with-undo"

    @Before
    fun engine() = HostEngine.require()

    private fun example(run: suspend CoroutineScope.(ModTestHarness) -> Unit) = runBlocking {
        ModTestHarness(folder.root).use { harness ->
            harness.install(File(System.getProperty("neri.mod.docs"), "examples/add-with-undo.js").readText())
            run(harness)
            assertTrue(harness.manager.logs.of(id).none { it.level == 'e' || it.level == 'w' })
        }
    }

    @Test
    fun theSentenceFollowsTheChoice() = example { harness ->
        val host = harness.services
        host.nobodyAnswers = true
        val open = launch { runCatching { harness.manager.runMenuItem(id, "add", host.song) } }
        harness.waitFor("the dialog") { host.dialogs.isNotEmpty() }
        val view = harness.manager.pages.open(id, checkNotNull(host.dialogs.single().page))
        view.load()
        fun about() = (view.state.value.find("about") as TextBlock).text
        assertEquals("歌单 1" to "这首歌已经在里面了", (view.state.value.find("playlist") as SelectBlock).options.first().title to about())
        view.edit("playlist", JsonPrimitive("2"))?.let { view.settle(it) }
        assertEquals("一共 1 首，周杰伦的有 0 首", about())
        assertEquals("""{playlist="2"}""", view.state.value.values().toString())
        view.close()
        open.cancel()
    }

    @Test
    fun aSongIsAddedAndTakenBack() = example { harness ->
        val host = harness.services
        host.answer = buildJsonObject { put("playlist", "2") }
        host.snackbarEnd = { ModSnackbarEnd.Action }
        harness.manager.runMenuItem(id, "add", host.song)
        assertEquals(listOf("add:2:晴天", "remove:2:晴天"), host.calls.takeLast(2))
        assertEquals("放进了「歌单 2」" to "撤销", host.snackbars.single().let { it.text to it.action })
        host.answer = null
        val before = host.calls.size
        harness.manager.runMenuItem(id, "add", host.song)
        assertEquals("closing the dialog changes nothing", before, host.calls.size)
    }
}
