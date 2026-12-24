package moe.ouom.neriplayer.ui.screen.mod.page

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.manifest.ModBarButton
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModIconLayer
import moe.ouom.neriplayer.mod.manifest.ModPageSpec
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.page.ButtonsBlock
import moe.ouom.neriplayer.mod.page.CoversBlock
import moe.ouom.neriplayer.mod.page.HeadingBlock
import moe.ouom.neriplayer.mod.page.InputBlock
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.page.ModBlock
import moe.ouom.neriplayer.mod.page.ModPageAction
import moe.ouom.neriplayer.mod.page.ModPageButton
import moe.ouom.neriplayer.mod.page.ModPageState
import moe.ouom.neriplayer.mod.page.ModPaging
import moe.ouom.neriplayer.mod.page.PageCover
import moe.ouom.neriplayer.mod.page.PageEdit
import moe.ouom.neriplayer.mod.page.PageInputKind
import moe.ouom.neriplayer.mod.page.PageRow
import moe.ouom.neriplayer.mod.page.SwitchBlock
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-xhdpi")
class ModPageScreenTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val fake = FakeModPages()
    private var left = 0

    private fun show(state: ModPageState, content: @Composable () -> Unit = { ModPageScreen(fake.link, { left++ }, false, fake.mods) }) {
        fake.state.value = state
        rule.setContent { MaterialTheme { CompositionLocalProvider(LocalSongMenuMods provides fake.mods, content = content) } }
        settle()
    }

    private fun settle(millis: Long = 600) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        rule.waitForIdle()
    }

    private fun ready(vararg blocks: ModBlock) = ModPageState("报告", blocks.toList(), ready = true)

    @Test
    fun tapsAndControlsReachTheMod() {
        show(
            ready(
                HeadingBlock("h", "最近", button = ModPageButton("全部", action = ModPageAction(open = ModPageTarget("all")))),
                ListBlock("l", listOf(PageRow("1", "晴天", action = ModPageAction(run = 1L)), PageRow("2", "稻香", enabled = false, action = ModPageAction(run = 2L)))),
                SwitchBlock("quiet", "安静"),
                ButtonsBlock("b", "button", listOf(ModPageButton("清空", action = ModPageAction(run = 3L)), ModPageButton("不能点", enabled = false)))
            )
        )
        for (name in listOf("晴天", "稻香", "安静", "清空", "全部")) rule.onNodeWithText(name).performClick()
        settle()
        runBlocking {
            verify(fake.view).press(1L, null)
            verify(fake.view, never()).press(2L, null)
            verify(fake.view).press(3L, null)
        }
        verify(fake.view).edit("quiet", JsonPrimitive(true))
        verify(fake.mods).openPage("a.b", ModPageTarget("all"))
        rule.onNodeWithText("不能点").assertIsNotEnabled()
    }

    @Test
    fun aSearchIsToldWithTheKeyboard() {
        show(ready(InputBlock("find", "search", PageInputKind.Search, placeholder = "搜索")))
        val edit = mock(PageEdit::class.java)
        `when`(fake.view.edit("find", JsonPrimitive("夜曲"))).thenReturn(edit)
        val field = rule.onNode(hasSetTextAction())
        field.performTextInput("夜曲")
        field.performImeAction()
        settle()
        runBlocking {
            verify(fake.view).settle(edit, true)
            verify(fake.view, never()).settle(edit, false)
        }
    }

    /** 两个标签的页面可能用同样的编号，一边正在输入的不能跑到另一边 */
    @Test
    fun whatIsTypedStaysOnItsPage() {
        val other = ModPageLink("a.b", ModPageTarget("other"))
        val state = ready(InputBlock("find", "input", placeholder = "搜索"))
        var link by mutableStateOf(fake.link)
        `when`(fake.mods.manager.pages.open(other.modId, other.target)).thenReturn(fake.view)
        show(state) {
            val page = key(link) { rememberModPage(link, mods = fake.mods) }
            ModPagePane(page, rememberLazyListState(), offlineMode = false)
        }
        rule.onNode(hasSetTextAction()).performTextInput("夜曲")
        settle()
        rule.onNode(hasSetTextAction()).assert(hasText("夜曲"))
        link = other
        settle(1_500)
        rule.onNode(hasSetTextAction()).assert(hasText("夜曲").not())
    }

    @Test
    fun aFailureOffersARetryAndKeepsWhatIsThere() {
        show(ModPageState("报告", error = IOException("断网了")))
        rule.onNodeWithText("断网了", substring = true).assertIsDisplayed()
        rule.onNodeWithText("重试").performClick()
        settle()
        runBlocking { verify(fake.view).load() }
        fake.state.value = ready(ListBlock("l", listOf(PageRow("1", "晴天")))).copy(error = IOException("断网了"))
        settle()
        rule.onNodeWithText("晴天").assertIsDisplayed()
        rule.onNodeWithText("断网了", substring = true).assertIsDisplayed()
    }

    @Test
    fun theEndOfAListAsksForMoreOnce() {
        val list = ListBlock("l", listOf(PageRow("1", "晴天")), ModPaging(5L))
        show(ready(list))
        settle()
        runBlocking { verify(fake.view).more("l") }
        fake.state.value = ready(list.copy(paging = ModPaging(5L, failed = true)))
        settle()
        runBlocking { verify(fake.view).more("l") }
    }

    @Test
    fun anItemMayHaveTheSameNameAsTheEndOfItsList() {
        val covers = CoversBlock("c", "covers", listOf(PageCover("more", "专辑")), grid = true, paging = ModPaging(6L, failed = true))
        show(ready(ListBlock("l", listOf(PageRow("more", "晴天")), ModPaging(5L, failed = true)), covers))
        rule.onNodeWithText("晴天").assertIsDisplayed()
        rule.onNodeWithText("专辑").assertExists()
    }

    @Test
    fun anIconThatCannotBeDrawnLeavesTheFirstLetter() {
        val broken = listOf("Mx y" to null, "M0 0" to "not a color").mapIndexed { index, (path, color) ->
            PageCover("$index", "晴天 $index", icon = ModIcon(listOf(ModIconLayer(path, color = color))))
        }
        show(ready(CoversBlock("c", "covers", broken, grid = true)))
        rule.onAllNodesWithText("晴").assertCountEquals(broken.size)
    }

    @Test
    fun theScriptCanCloseThePage() {
        show(ready())
        assertEquals(0, left)
        fake.state.value = ready().copy(finished = true)
        settle()
        assertEquals(1, left)
    }

    @Test
    fun aPageWithoutItsModSaysSo() {
        show(ready(HeadingBlock("h", "最近")))
        fake.installed.value = emptyList()
        settle(1_500)
        rule.onNodeWithText(rule.activity.getString(CoreCommonR.string.mod_page_gone)).assertIsDisplayed()
    }

    @Test
    fun aPageUsedAsATabKeepsItsActions() {
        val actions = listOf("保存", "清空", "没有动作").mapIndexed { index, name ->
            ModPageButton(name, action = ModPageAction(run = index + 1L).takeIf { index < 2 })
        }
        show(ready().copy(actions = actions + ModPageButton("导出", action = ModPageAction(run = 9L)))) {
            Row { PageActions(rememberModPage(fake.link, mods = fake.mods), shown = 2) }
        }
        rule.onNodeWithText("保存").performClick()
        rule.onNodeWithContentDescription(rule.activity.getString(CoreCommonR.string.cd_more_actions)).performClick()
        settle()
        rule.onNodeWithText("没有动作", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("导出", useUnmergedTree = true).performClick()
        settle()
        runBlocking {
            verify(fake.view).press(1L, null)
            verify(fake.view).press(9L, null)
        }
    }

    @Test
    fun manyButtonsShareAMenu() {
        val names = listOf("报告", "清单", "随机")
        fake.installed.value = listOf(
            fake.mod(
                contributions = ModContributions(
                    pages = listOf(ModPageSpec("report", "报告")),
                    buttons = names.map { ModBarButton(it, ModBars.HOME, it, page = ModPageTarget("report").takeIf { _ -> it == "清单" }, badge = "3".takeIf { _ -> it == "报告" }) }
                )
            )
        )
        show(ready()) { Row { ModBarButtons(ModBars.HOME) } }
        rule.onNodeWithContentDescription("报告", useUnmergedTree = true).assertIsDisplayed()
        // 一处是给读屏的，后一处是画出来的角标。数字和按钮一起念，不是另外一项
        rule.onAllNodesWithText("3", useUnmergedTree = true).assertCountEquals(2).onLast().assertIsDisplayed()
        rule.onNodeWithText("3").assertContentDescriptionEquals("报告").assertHasClickAction()
        rule.onNodeWithContentDescription("报告", useUnmergedTree = true).performClick()
        verify(fake.mods).pressBar("a.b", "报告")
        rule.onNodeWithText("清单").assertDoesNotExist()
        rule.onNodeWithContentDescription(rule.activity.getString(CoreCommonR.string.mod_page_title)).performClick()
        settle()
        rule.onNodeWithText("随机", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("清单", useUnmergedTree = true).performClick()
        verify(fake.mods).openPage("a.b", ModPageTarget("report"))
        fake.installed.value = listOf(fake.mod(permissions = setOf("ui.page")))
        settle()
        rule.onNodeWithContentDescription("报告", useUnmergedTree = true).assertDoesNotExist()
    }
}
