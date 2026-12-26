package moe.ouom.neriplayer.ui.screen.mod.trace

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import java.io.File
import java.util.Calendar
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModMenuItem
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.trace.ModTraces
import moe.ouom.neriplayer.mod.trace.TraceEntry
import moe.ouom.neriplayer.mod.trace.TraceKind
import moe.ouom.neriplayer.mod.trace.TraceProblem
import moe.ouom.neriplayer.mod.trace.TraceResult
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp")
class ModTraceScreenTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()
    private val manual = ModAuthoring({ File("../np-submodule/NeriPlayer-Core/mod/assets/mod", it).readText() }, { "zh-CN" }).manual()
    private val mod = InstalledMod(
        ModManifest("a.b", ModKind.Neri, "整理歌单", "1.2"), sha256 = "", contributions = ModContributions(menu = listOf(ModMenuItem("export", "导出")))
    )
    private val state = ModTraceState()
    private var cleared = false

    /** 今天中午，不会因为运行测试的时刻而跨到昨天 */
    private val noon = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0) }.timeInMillis
    private var nextId = 1L

    private fun entry(name: String, permission: ModPermission? = null, kind: TraceKind = TraceKind.Request, subject: String? = null, time: Long = noon) =
        TraceEntry(kind, name, id = nextId++, permission = permission?.id, subject = subject, since = time, until = time, micros = 250_000L)

    private val entries = listOf(
        entry("library.add", ModPermission.LibraryWrite, subject = "常听").copy(items = 3, cause = "menu.export"),
        entry(ModTraces.FETCH, ModPermission.Network, subject = "api.example.com").copy(count = 4),
        entry(ModTraces.FETCH, ModPermission.Network, subject = "other.example.com").copy(result = TraceResult.Refused, problem = TraceProblem.OUTSIDE),
        entry("player.current", ModPermission.PlayerRead),
        entry("menu.export", ModPermission.Menu, TraceKind.Call, time = noon - 24 * 3_600_000L)
    )

    private fun ComponentActivity.text() = ModTraceText(resources, mod, manual, mapOf("netease" to "网易云音乐"))

    private fun open(shown: List<TraceEntry>? = entries) = rule.setContent {
        NeriTheme(false, false, false, "4F6BED") { ModTraceScreen(shown, rule.activity.text(), state, { cleared = true }) {} }
    }

    /** 最上面的数字，和下面同名的筛选不是一个 */
    private fun tile(label: String) = rule.onAllNodes(hasText(label) and hasClickAction()).onFirst()

    /** 筛选一直停在顶上，照名字滚的话停在它那里，数字可能只露出一半 */
    private fun reachNumbers() = rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToIndex(0)

    private fun reach(text: String) = rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text))

    @Test
    fun numbersFiltersAndDetailsTellTheStory() {
        open()
        rule.onNodeWithText("api.example.com  4").assertIsDisplayed()
        reach("往「常听」加歌")
        rule.onNodeWithText("往「常听」加歌").assertIsDisplayed().performClick()
        rule.waitForIdle()
        reach("library.add")
        rule.onNodeWithText("library.add").assertIsDisplayed()
        rule.onNodeWithText("修改本地歌单").assertIsDisplayed()
        reach("昨天")

        // 点数字只看那一类
        reachNumbers()
        tile("被拒绝").performClick()
        rule.waitForIdle()
        assertEquals(ModTraceFilter.Refused, state.filter)
        reach("连接 other.example.com")
        rule.onNodeWithText("这个网站不在它说明过的名单里").assertIsDisplayed()
        rule.onNodeWithText("往「常听」加歌").assertDoesNotExist()
        reachNumbers()
        tile("被拒绝").performClick()
        rule.waitForIdle()
        assertEquals(ModTraceFilter.All, state.filter)
    }

    /** 名字查不到、对方不接，都没有连上，不能说它连过那个网站 */
    @Test
    fun onlySitesThatWereReachedAreCounted() {
        fun fetch(host: String) = entry(ModTraces.FETCH, ModPermission.Network, subject = host)
        val summary = ModTraceSummary(
            listOf(
                fetch("a.example.com").copy(count = 2), fetch("busy.example.com").copy(result = TraceResult.Failed, problem = "@status:503"),
                fetch("typo.example.com").copy(result = TraceResult.Failed, problem = TraceProblem.HOST),
                fetch("closed.example.com").copy(result = TraceResult.Failed, problem = TraceProblem.CONNECT),
                fetch("other.example.com").copy(result = TraceResult.Refused, problem = TraceProblem.OUTSIDE),
                entry("host", ModPermission.Network, TraceKind.Host, "before.example.com"), entry("player.current", ModPermission.PlayerRead, subject = "晴天")
            )
        )
        assertEquals(listOf("a.example.com" to 2, "busy.example.com" to 1, "before.example.com" to 0), summary.sites)
        assertEquals(1, summary.refused)
    }

    @Test
    fun searchFindsWhatIsOnScreen() {
        open()
        rule.onNode(hasSetTextAction()).performTextInput("导出")
        rule.waitForIdle()
        reach("往「常听」加歌")
        rule.onNodeWithText("往「常听」加歌").assertIsDisplayed()
        rule.onNodeWithText("查看正在播放的歌").assertDoesNotExist()
    }

    @Test
    fun clearingAsksFirst() {
        open()
        rule.onNodeWithContentDescription("清空").performClick()
        rule.waitForIdle()
        assertFalse(cleared)
        rule.onNodeWithText("已经记下的都会删掉，不能恢复").assertIsDisplayed()
        rule.onNodeWithText("清空").performClick()
        rule.waitForIdle()
        assertTrue(cleared)
    }

    @Test
    fun nothingYetIsSaidInWords() {
        open(emptyList())
        rule.onNodeWithText("还没有记录。用一用这个模组，它做的事会列在这里").assertIsDisplayed()
        rule.onNodeWithContentDescription("清空").assertDoesNotExist()
    }

    /** 接口大全里有的每个接口、钩子和事件都说得出一句平常话，不会把技术名称摆在标题里 */
    @Test
    fun everyKnownNameHasAnEverydayTitle() {
        val text = rule.activity.text()
        val other = text.title(entry("nobody.knows"))
        val names = manual.topics.filter { it.group in setOf("platform", "hooks", "menu", "player", "library", "network", "storage") }.map { it.name.removePrefix("neri.") }
            .filter { '.' in it } + listOf("player.repeat", "player.shuffle", "player.speed", "account.session", "account.expire", "source.url", "source.login.qr", "lx.request")
        for (name in names) {
            val title = text.title(entry(name, kind = if (name.startsWith("source") || name.startsWith("lx")) TraceKind.Call else TraceKind.Request))
            assertTrue("$name → $title", title != other && title.none { it in 'A'..'z' })
        }
        assertEquals("控制播放", text.title(entry("player.future", ModPermission.PlayerControl)))
        assertEquals("通知它：换歌", text.title(entry("player.track", kind = TraceKind.Event)))
        assertEquals("取消收藏「晴天」", text.title(entry("library.setFavorite", subject = "晴天").copy(on = false)))
    }

    @Test
    fun problemsAreExplained() {
        val text = rule.activity.text()
        fun said(problem: String?, result: TraceResult = TraceResult.Failed) =
            text.problem(entry("player.next", ModPermission.PlayerControl).copy(problem = problem, result = result))
        assertNull(said(null))
        assertEquals("没有「控制播放」权限", said(null, TraceResult.Refused))
        assertEquals("网站返回 404", said("@status:404"))
        assertEquals("脚本第 12 行出错", said("@script:12"))
        assertEquals("脚本出错", said("@script"))
        assertEquals("你没有同意", said("@declined"))
        assertEquals("the queue is empty", said("the queue is empty"))
        for (code in listOf(TraceProblem.TIMEOUT, TraceProblem.HOST, TraceProblem.CONNECT, TraceProblem.SECURE, TraceProblem.ARGUMENTS, TraceProblem.UNASKED)) {
            assertFalse(code, '@' in said(code).orEmpty())
        }
    }

    @Test
    fun sharedTextKeepsDaysAndNames() {
        val shared = rule.activity.text().share(entries)
        assertTrue(shared, shared.startsWith("整理歌单 1.2 · 执行轨迹"))
        assertTrue(shared, "今天" in shared && "昨天" in shared)
        assertTrue(shared, shared.lines().any { "连接 api.example.com" in it && "×4" in it && ModTraces.FETCH in it })
        assertTrue(shared, shared.lines().any { "起因：菜单「导出」" in it })
    }
}
