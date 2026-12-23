package moe.ouom.neriplayer.ui.screen.tab.home

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModHomeSpec
import moe.ouom.neriplayer.mod.manifest.ModPageSpec
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.page.HeadingBlock
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.ModPageState
import moe.ouom.neriplayer.mod.page.PageRow
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.screen.mod.page.FakeModPages
import moe.ouom.neriplayer.ui.theme.NeriTheme
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-xhdpi")
class HomeStageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val fake = FakeModPages()
    private val stage = HomeStageState()
    private val feeds = mock(HomeViewModel::class.java)
    private val answers = mutableListOf<Boolean?>()
    private val replaced get() = answers.last()
    private var settingsOpened = 0
    private var drawn = 0
    private val grid = LazyGridState()
    private var shown by mutableStateOf(listOf("continue", "radar", "trending"))
    private val taking = ModHomeSpec(page = ModPageTarget("report"))

    @Before
    fun takesHomeBack() {
        doAnswer { fake.installed.value = fake.installed.value.map { it.copy(homeTurn = -1) } }.`when`(fake.desk).choose(null)
        doAnswer { fake.installed.value = fake.installed.value.map { it.copy(homeTurn = 1) } }.`when`(fake.desk).choose("a.b")
    }

    private fun mod(home: ModHomeSpec?) = fake.mod(
        contributions = ModContributions(pages = listOf(ModPageSpec("report", "听歌报告")), home = home), permissions = setOf("ui.page", "ui.home")
    )

    private fun wants(home: ModHomeSpec?) {
        fake.installed.value = listOf(mod(home))
    }

    @Composable
    private fun Native() {
        drawn++
        HomeFeeds(feeds, offlineMode = false)
        val order = LocalHomeArrangement.current.follow(grid, shown)
        LazyVerticalGrid(GridCells.Fixed(1), Modifier.width(300.dp).height(240.dp), grid) {
            order.forEach { id -> homeItem(id) { Box(Modifier.height(100.dp)) { Text("自带的 $id") } } }
        }
    }

    private fun show(mods: Boolean = true, theme: @Composable (@Composable () -> Unit) -> Unit = { MaterialTheme(content = it) }) {
        rule.setContent {
            CompositionLocalProvider(LocalSongMenuMods provides fake.mods.takeIf { mods }) {
                theme {
                    answers += rememberHomeReplaced()
                    HomeStage(stage, offlineMode = false, onOpenSettings = { settingsOpened++ }, pageModifier = Modifier.fillMaxSize()) { Native() }
                }
            }
        }
        settle()
    }

    private fun settle(millis: Long = 1_500) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        rule.waitForIdle()
    }

    private fun text(id: Int, vararg args: Any) = rule.activity.getString(id, *args)
    private fun menu() = rule.onNodeWithContentDescription(text(CoreCommonR.string.mod_home_from, "听歌报告"))
    private fun ready() = ModPageState("我的首页", listOf(HeadingBlock("h", "早上好")), ready = true)

    private fun assertNative() {
        rule.onNodeWithText("自带的 continue").assertIsDisplayed()
        rule.onAllNodesWithText("早上好").assertCountEquals(0)
    }

    @Test
    fun withoutAModHomeIsTheAppsOwn() {
        show(mods = false)
        assertNative()
        assertEquals(false, replaced)
        assertFalse(runBlocking { stage.scrollToTop() })
        verify(feeds).setOfflineMode(false)
    }

    @Test
    fun aPageTakesThePlaceOfHomeAndGivesItBackInTwoTaps() {
        wants(taking)
        fake.state.value = ready()
        show()
        rule.onNodeWithText("早上好").assertIsDisplayed()
        assertEquals("the app's own Home is not even composed", 0, drawn)
        assertEquals(true, replaced)
        verify(feeds, never()).setOfflineMode(false)

        menu().performClick()
        settle()
        rule.onNodeWithText(text(CoreCommonR.string.mod_home_settings)).performClick()
        settle()
        assertEquals(1, settingsOpened)

        menu().performClick()
        settle()
        rule.onNodeWithText(text(CoreCommonR.string.mod_home_own)).performClick()
        settle()
        assertNative()
        assertEquals(false, replaced)
        assertNull("the page is gone, so is the way to scroll it", stage.scroller)
    }

    @Test
    fun nothingIsDrawnBeforeItIsKnownWhoHasHome() {
        `when`(fake.manager.isLoaded).thenReturn(false)
        wants(taking)
        fake.state.value = ready()
        show()
        assertNull("the app does not guess", answers.first())
        rule.onNodeWithText("早上好").assertIsDisplayed()
        assertEquals("the app's own Home did not flash", 0, drawn)
    }

    @Test
    fun theFeedsStopWhileNobodySeesThem() {
        wants(null)
        fake.state.value = ready()
        show()
        assertNative()
        verify(feeds, never()).setOfflineMode(true)
        wants(taking)
        settle()
        rule.onNodeWithText("早上好").assertIsDisplayed()
        verify(feeds).setOfflineMode(true)
        fake.installed.value = emptyList()
        settle()
        assertNative()
    }

    @Test
    fun homeComesBackWhenTheModIsOffFailsOrMayNotAnyMore() {
        wants(taking)
        fake.state.value = ready()
        show()
        val on = mod(taking)
        for (gone in listOf(on.copy(enabled = false), on.copy(grants = setOf("ui.page")), on.copy(contributions = ModContributions(home = taking)))) {
            fake.installed.value = listOf(gone)
            settle()
            assertNative()
            fake.installed.value = listOf(on)
            settle()
            rule.onNodeWithText("早上好").assertIsDisplayed()
        }
    }

    @Test
    fun aPageThatFailsSaysWhyAndOffersBothWaysOut() {
        wants(taking)
        fake.state.value = ModPageState("我的首页", error = IOException("服务器没有回答"))
        show()
        rule.onNodeWithText(text(CoreCommonR.string.mod_home_failed, "听歌报告")).assertIsDisplayed()
        rule.onNodeWithText("服务器没有回答", substring = true).assertIsDisplayed()
        rule.onNodeWithText(text(CoreCommonR.string.server_retry)).performClick()
        settle()
        runBlocking { verify(fake.view).load() }
        fake.state.value = ready()
        settle()
        rule.onNodeWithText("早上好").assertIsDisplayed()

        fake.state.value = ModPageState("我的首页", error = IOException("x"))
        settle()
        rule.onNodeWithText(text(CoreCommonR.string.mod_home_own)).performClick()
        settle()
        assertNative()
    }

    @Test
    fun choosingTheTabAgainScrollsThePageToTheTop() {
        wants(taking)
        fake.state.value = ModPageState("我的首页", listOf(ListBlock("l", List(60) { PageRow("$it", "第 $it 行") })), ready = true)
        lateinit var scope: CoroutineScope
        show(
            theme = { content ->
                scope = rememberCoroutineScope()
                NeriTheme(
                    followSystemDark = false, forceDark = false, dynamicColor = false, seedColorHex = "6750A4", uiStyle = UiStyle.Clean,
                    animateColors = false, content = content
                )
            }
        )
        rule.onNodeWithText("第 0 行").assertIsDisplayed()
        repeat(3) { rule.onRoot().performTouchInput { swipeUp() } }
        settle()
        rule.onAllNodesWithText("第 0 行").assertCountEquals(0)
        var handled: Boolean? = null
        scope.launch { handled = stage.scrollToTop() }
        settle()
        assertEquals(true, handled)
        rule.onNodeWithText("第 0 行").assertIsDisplayed()
    }

    @Test
    fun aModPutsTheSectionsInOrderAndTheUserKeepsLookingAtTheTop() {
        wants(null)
        show()
        assertEquals(0, grid.firstVisibleItemIndex)
        wants(ModHomeSpec(order = listOf("trending"), hidden = listOf("radar")))
        settle()
        assertEquals(listOf("trending", "continue"), grid.layoutInfo.visibleItemsInfo.map { it.key })
        assertEquals("the new first section is in sight", 0, grid.firstVisibleItemIndex)
        verify(fake.desk).checkHidden("a.b", shown, ModHomeSpec(order = listOf("trending"), hidden = listOf("radar")))
        assertEquals("the page of the app stays", false, replaced)
        wants(null)
        settle()
        assertEquals(shown, grid.layoutInfo.visibleItemsInfo.map { it.key })
    }
}
