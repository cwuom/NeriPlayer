package moe.ouom.neriplayer.ui.screen.tab.library

import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.data.model.library.LocalAlbumSummary
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.ui.animation.LocalPageOnScreen
import moe.ouom.neriplayer.ui.component.common.keepPagerOnTabAcrossReorder
import moe.ouom.neriplayer.ui.navigation.miniplayer.LocalMiniPlayerScrollReveal
import moe.ouom.neriplayer.ui.screen.local.LocalLibraryBrowser
import moe.ouom.neriplayer.ui.screen.local.LocalLocalLibraryBrowser
import moe.ouom.neriplayer.ui.screen.mod.source.LocalModPlaylistOpener
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.BILI
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.FAVORITE
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.LOCAL
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.MY_MUSIC
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.NETEASE
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.YTMUSIC
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w900dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibraryPagerTabSyncTest {
    private var animationScale = 1f

    @get:Rule val composeRule = createComposeRule(
        effectContext = object : MotionDurationScale {
            override val scaleFactor get() = animationScale
        }
    )

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val defaultOrder = listOf(LOCAL, FAVORITE, NETEASE, YTMUSIC, BILI, MY_MUSIC)
    private val customOrder = listOf(BILI, MY_MUSIC, LOCAL, FAVORITE, NETEASE, YTMUSIC)

    /** null 表示还没读出来，这时页面先按默认顺序显示 */
    private val savedOrder = MutableStateFlow<List<LibraryTab>?>(defaultOrder)
    private var shownOrder = defaultOrder
    private val reported = mutableListOf<LibraryTab>()
    private lateinit var pager: PagerState
    private var pageClick: @Composable (stay: () -> Unit) -> () -> Unit = { it }

    /** 外层打开详情页时，宿主最后收到的标签 */
    private val openedFrom = mutableListOf<LibraryTab>()
    private var miniPlayerReveals = 0
    private var onScreen by mutableStateOf(true)
    private val browser = LocalLibraryBrowser({ itemOpened() }, { itemOpened() }, { itemOpened() })

    @Test
    fun `tapping a far tab ends on that tab`() = assertFarTabsOpen()

    @Test
    fun `tapping a far tab ends on that tab when frames are slow`() {
        // 一帧就走完整段动画，和第一次搭页面要卡几百毫秒的设备一样
        animationScale = 0.02f
        assertFarTabsOpen()
    }

    private fun assertFarTabsOpen() {
        composeRule.setContent { Library(savedTab = LOCAL) }
        val tapped = listOf(MY_MUSIC, LOCAL, NETEASE, LOCAL, BILI, FAVORITE, MY_MUSIC, YTMUSIC, FAVORITE)

        val opened = tapped.map { tab ->
            tab(tab).performClick()
            composeRule.waitForIdle()
            shownOrder[pager.currentPage]
        }

        assertEquals(tapped, opened)
        assertShows(tapped.last())
        assertEquals("tabs passed on the way are not a choice", tapped, reported)
    }

    @Test
    fun `a second tap during the animation wins`() {
        composeRule.setContent { Library(savedTab = LOCAL) }
        composeRule.waitForIdle()

        tapAndStopHalfway(MY_MUSIC)
        tab(FAVORITE).performClick()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertShows(FAVORITE)
        assertEquals("only the two tapped tabs", listOf(MY_MUSIC, FAVORITE), reported)
    }

    @Test
    fun `a tap right after the pager stops wins`() {
        composeRule.setContent { Library(savedTab = LOCAL) }
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        tab(MY_MUSIC).performClick()
        composeRule.mainClock.advanceTimeUntil { pager.currentPage == shownOrder.indexOf(MY_MUSIC) && !pager.isScrollInProgress }
        // 分页刚停下、还没重组，这时点下一个标签；直接触发点击，不推进时钟
        tab(LOCAL).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertShows(LOCAL)
        assertEquals(listOf(MY_MUSIC, LOCAL), reported)
    }

    @Test
    fun `swiping highlights the tab under the finger and reports it after the release`() {
        composeRule.setContent { Library(savedTab = LOCAL) }

        pagerNode().performTouchInput {
            down(centerRight - Offset(20f, 0f))
            repeat(10) { moveBy(Offset(-width * 0.07f, 0f)) }
        }
        composeRule.waitForIdle()
        tab(FAVORITE).assertIsSelected()
        assertEquals("the finger is still down", emptyList<LibraryTab>(), reported)

        pagerNode().performTouchInput { up() }
        composeRule.waitForIdle()
        assertShows(FAVORITE)
        assertEquals(listOf(FAVORITE), reported)

        pagerNode().performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        assertShows(NETEASE)
        assertEquals(listOf(FAVORITE, NETEASE), reported)
    }

    @Test
    fun `another tab brings back the mini player hidden by scrolling`() {
        composeRule.setContent { Library(savedTab = LOCAL) }
        composeRule.waitForIdle()
        assertEquals("opening the page is not a switch", 0, miniPlayerReveals)

        tab(FAVORITE).performClick()
        composeRule.waitForIdle()
        assertEquals(1, miniPlayerReveals)

        pagerNode().performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        assertShows(NETEASE)
        assertEquals(2, miniPlayerReveals)
    }

    @Test
    fun `a page kept in the background leaves the mini player alone`() {
        onScreen = false
        composeRule.setContent { Library(savedTab = LOCAL) }
        composeRule.waitForIdle()

        composeRule.runOnIdle { savedOrder.value = customOrder }
        composeRule.waitForIdle()

        assertShows(LOCAL)
        assertEquals(0, miniPlayerReveals)
    }

    @Test
    fun `the first tab of an order that loads later is opened`() {
        savedOrder.value = null
        composeRule.setContent { Library(savedTab = null) }
        composeRule.waitForIdle()
        assertEquals("the default order is not a choice", emptyList<LibraryTab>(), reported)

        composeRule.runOnIdle { savedOrder.value = customOrder }
        composeRule.waitForIdle()

        assertShows(BILI)
        assertEquals(listOf(BILI), reported)
    }

    @Test
    fun `an order that finishes loading during the animation keeps the tapped tab`() {
        savedOrder.value = null
        composeRule.setContent { Library(savedTab = null) }
        composeRule.waitForIdle()

        tapAndStopHalfway(MY_MUSIC)
        savedOrder.value = defaultOrder
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertShows(MY_MUSIC)
        assertEquals(MY_MUSIC, reported.last())
    }

    @Test
    fun `an order that changes during the animation keeps the tapped tab`() {
        composeRule.setContent { Library(savedTab = LOCAL) }
        composeRule.waitForIdle()

        tapAndStopHalfway(MY_MUSIC)
        savedOrder.value = customOrder
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertShows(MY_MUSIC)
        assertEquals("the tab passed at that moment is not a choice", listOf(MY_MUSIC), reported)
    }

    @Test
    fun `a first tap before the order is known is kept`() {
        savedOrder.value = null
        composeRule.setContent { Library(savedTab = null) }
        composeRule.waitForIdle()

        tab(MY_MUSIC).performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { savedOrder.value = customOrder }
        composeRule.waitForIdle()

        assertShows(MY_MUSIC)
        assertEquals(listOf(MY_MUSIC), reported)
    }

    @Test
    fun `an item opened during the animation keeps its own tab`() = assertOpeningKeepsTab { stay ->
        { stay(); itemOpened() }
    }

    @Test
    fun `a mod playlist opened during the animation keeps its own tab`() = assertOpeningKeepsTab {
        LocalModPlaylistOpener.current.let { open -> { open?.invoke(ModPlaylist("a.b", "1", "mix")) } }
    }

    @Test
    fun `a local folder opened during the animation keeps its own tab`() = assertOpeningKeepsTab {
        LocalLocalLibraryBrowser.current.let { browser -> { browser?.openFolder?.invoke("Music") } }
    }

    @Test
    fun `a local album opened during the animation keeps its own tab`() = assertOpeningKeepsTab {
        LocalLocalLibraryBrowser.current.let { browser -> { browser?.openAlbum?.invoke(LocalAlbumSummary("key", "title", "artist", false, null, emptyList())) } }
    }

    @Test
    fun `the local import page opened during the animation keeps its own tab`() = assertOpeningKeepsTab {
        LocalLocalLibraryBrowser.current.let { browser -> { browser?.openImport?.invoke() } }
    }

    @Test
    fun `dragging back during the animation gives up the tapped tab`() {
        composeRule.setContent { Library(savedTab = LOCAL) }
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        tab(FAVORITE).performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        assertTrue(pager.isScrollInProgress)
        pagerNode().performTouchInput {
            down(centerLeft + Offset(20f, 0f))
            repeat(10) { moveBy(Offset(width * 0.08f, 0f)) }
            up()
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertShows(LOCAL)
        assertEquals("the page ends where it started", listOf(FAVORITE, LOCAL), reported)
    }

    @Test
    fun `the saved tab stays open when the order loads later`() {
        savedOrder.value = null
        composeRule.setContent { Library(savedTab = MY_MUSIC) }
        composeRule.waitForIdle()
        assertShows(MY_MUSIC)

        composeRule.runOnIdle { savedOrder.value = customOrder }
        composeRule.waitForIdle()

        assertShows(MY_MUSIC)
        assertEquals(emptyList<LibraryTab>(), reported)
    }

    @Test
    fun `the tapped tab is restored`() = assertRestoresTappedTab(defaultOrder)

    @Test
    fun `the tapped tab is restored before the custom order loads`() = assertRestoresTappedTab(customOrder)

    private fun assertRestoresTappedTab(tabs: List<LibraryTab>) {
        savedOrder.value = tabs
        val restoration = StateRestorationTester(composeRule)
        restoration.setContent { Library(savedTab = LOCAL) }
        tab(MY_MUSIC).performClick()
        composeRule.waitForIdle()
        reported.clear()

        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        assertShows(MY_MUSIC)
        assertEquals(emptyList<LibraryTab>(), reported)
    }

    /** 走到半路：已经离开起点那一页，但还没到目标页 */
    private fun tapAndStopHalfway(target: LibraryTab) {
        val from = pager.currentPage
        composeRule.mainClock.autoAdvance = false
        tab(target).performClick()
        composeRule.mainClock.advanceTimeUntil { pager.currentPage != from }
        assertTrue(pager.isScrollInProgress)
        assertTrue(pager.currentPage != shownOrder.indexOf(target))
    }

    /** 滚动中的触摸会先停住分页，读屏的点击不会；退出过渡时页面还在，所以点开以后时钟接着走 */
    private fun assertOpeningKeepsTab(opener: @Composable (stay: () -> Unit) -> () -> Unit) {
        pageClick = opener
        composeRule.setContent { Library(savedTab = LOCAL) }
        composeRule.waitForIdle()

        tapAndStopHalfway(MY_MUSIC)
        val source = shownOrder[pager.currentPage]
        composeRule.onNodeWithText(pageText(source)).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertEquals("the host knows the tab when the item opens", listOf(source), openedFrom)
        assertShows(source)
        assertEquals("the animation reports nothing afterwards", listOf(MY_MUSIC, source), reported)
    }

    private fun itemOpened() {
        openedFrom += reported.last()
    }

    private fun assertShows(tab: LibraryTab) {
        assertEquals(tab, shownOrder[pager.currentPage])
        composeRule.onNodeWithText(pageText(tab)).assertIsDisplayed()
        tab(tab).assertIsSelected()
    }

    private fun tab(tab: LibraryTab) = composeRule.onNodeWithText(context.getString(tab.labelResId))

    private fun pagerNode() = composeRule.onNodeWithTag(PAGER_TAG)

    private fun pageText(tab: LibraryTab) = "page ${tab.storageKey}"

    /** 和媒体库页面一样接线，页面内容换成文字；选中的标签由宿主保存 */
    @Composable
    private fun Library(savedTab: LibraryTab?) {
        var selectedTab by rememberSaveable(stateSaver = LibraryTab.Saver) { mutableStateOf(savedTab) }
        val loadedOrder by remember { savedOrder.map { it } }.collectAsState(initial = null)
        val tabs = loadedOrder ?: defaultOrder
        shownOrder = tabs
        val pagerState = rememberPagerState(libraryTabPageOf(tabs, selectedTab)) { tabs.size }
        pager = pagerState
        val shownTab = keepPagerOnTabAcrossReorder(pagerState, tabs, holdTab = selectedTab != null)
        val scope = rememberCoroutineScope()
        val tabOrder = LibraryTabOrder(tabs, loaded = loadedOrder != null, customized = false, save = { true }, reset = { true })
        val report = { tab: LibraryTab ->
            if (tab != selectedTab) reported += tab
            selectedTab = tab
        }
        LibraryPagerTabSync(pagerState, tabOrder, selectedTab, report)
        NeriTheme(
            followSystemDark = false,
            forceDark = false,
            dynamicColor = false,
            seedColorHex = "#6750A4",
            uiStyle = UiStyle.Material,
            animateColors = false
        ) {
            Column(Modifier.fillMaxSize()) {
                LibraryMainTabs(
                    tabs = tabs,
                    selectedTabIndex = tabs.indexOf(shownTab),
                    onTabSelected = { index -> tabOrder.open(index, pagerState, scope, report) }
                )
                CompositionLocalProvider(
                    LocalLocalLibraryBrowser provides browser,
                    LocalModPlaylistOpener provides { itemOpened() },
                    LocalMiniPlayerScrollReveal provides { miniPlayerReveals++ },
                    LocalPageOnScreen provides onScreen
                ) {
                    LibraryPager(pagerState, tabOrder, report, Modifier.testTag(PAGER_TAG)) { tab, stay ->
                        Text(pageText(tab), Modifier.fillMaxSize().clickable(onClick = pageClick(stay)))
                    }
                }
            }
        }
    }

    private companion object {
        const val PAGER_TAG = "library_pager"
    }
}
