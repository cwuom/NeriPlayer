package moe.ouom.neriplayer.ui.screen.tab.home

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarState
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.theme.NeriMotionStyle
import moe.ouom.neriplayer.ui.theme.NeriTheme
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeNeteasePlaylistSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeUiState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomePlaylistSource
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h1000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalMaterial3Api::class)
class HomeScreenGridLayoutTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private var originalProcessName: String? = null
    private val originalCleanMotion = NeriMotionStyle.clean
    private var contentVisible by mutableStateOf(true)

    @Before
    fun allowUserDatabaseInTestProcess() {
        originalProcessName = application.applicationInfo.processName
        application.applicationInfo.processName = Application.getProcessName()
    }

    @After
    fun restoreMotionStyle() {
        try {
            composeRule.runOnIdle { contentVisible = false }
            composeRule.waitForIdle()
        } finally {
            application.applicationInfo.processName = originalProcessName
            NeriMotionStyle.clean = originalCleanMotion
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h1000dp-mdpi")
    fun cleanHomeKeepsTwoClickablePlaylistCardsOnA320DpPhone() {
        assertTwoColumnHome(widthDp = 320f, density = 1f)
    }

    @Test
    fun cleanHomeKeepsTwoClickablePlaylistCardsOnA360DpPhone() {
        assertTwoColumnHome(widthDp = 360f, density = 1f)
    }

    @Test
    @Config(qualifiers = "w320dp-h1000dp-440dpi")
    fun cleanHomeKeepsTwoColumnsWhenFractionalDensityRoundsTheGutters() {
        assertTwoColumnHome(widthDp = 320f, density = 2.75f)
    }

    @Test
    fun bothThemesKeepTheExpandedMaterialTitleBelowTheActionsAndCollapseTogether() {
        var style by mutableStateOf(UiStyle.Material)
        lateinit var bar: TopAppBarState
        var refreshes = 0
        composeRule.setContent {
            if (contentVisible) {
                HomeTheme(style) {
                    Column {
                        bar = rememberTopAppBarState()
                        HomeTitleBar(
                            title = "NeriPlayer",
                            gridSpec = homeGridSpec(tabletLayout = false, clean = style == UiStyle.Clean),
                            scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(bar),
                            actions = { TextButton(onClick = { refreshes++ }) { Text("Refresh") } }
                        )
                        Text("First section")
                    }
                }
            }
        }

        fun bounds(text: String) = composeRule.onNodeWithText(text).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        fun title() = composeRule.onAllNodesWithText("NeriPlayer").fetchSemanticsNodes()
            .maxBy { it.boundsInRoot.bottom }.boundsInRoot

        val materialTitle = title()
        val action = bounds("Refresh")
        val expanded = bounds("First section").top
        assertTrue(materialTitle.top > action.bottom)
        assertEquals(24f, materialTitle.left, 1f)
        assertTrue(expanded > 140f)
        composeRule.runOnIdle { style = UiStyle.Clean }
        assertEquals(materialTitle.left, title().left, 0.5f)
        assertEquals(materialTitle.bottom, title().bottom, 2f)
        assertEquals(action.top, bounds("Refresh").top, 1f)
        assertEquals(expanded, bounds("First section").top, 2f)

        composeRule.runOnIdle { bar.heightOffset = bar.heightOffsetLimit }
        assertTrue(bounds("First section").top < action.bottom + 40f)
        composeRule.onNodeWithText("Refresh").performClick()
        composeRule.runOnIdle {
            assertEquals(1, refreshes)
            bar.heightOffset = 0f
        }
        assertEquals(expanded, bounds("First section").top, 2f)
    }

    @Test
    @Config(qualifiers = "w1600dp-h900dp-mdpi")
    fun greetingStaysUnderTheTitleInVeryWideWindows() {
        composeRule.setContent {
            HomeTheme(UiStyle.Material) {
                Column {
                    HomeTitleBar(
                        title = "NeriPlayer",
                        gridSpec = homeGridSpec(tabletLayout = true, clean = false),
                        scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState()),
                        actions = {}
                    )
                }
            }
        }

        val title = composeRule.onAllNodesWithText("NeriPlayer").fetchSemanticsNodes().maxBy { it.boundsInRoot.bottom }
        assertEquals(title.boundsInRoot.left, composeRule.onNodeWithText(" · ", substring = true).fetchSemanticsNode().boundsInRoot.left, 1f)
    }

    @Test
    fun cleanHomeGridReachesTheScreenBottomUnderTheGestureBar() {
        val playlists = gridPlaylists(count = 12)
        val factory = homeViewModelFactory(playlists)
        lateinit var gridState: LazyGridState
        var density = 0f

        composeRule.setContent {
            if (contentVisible) {
                val owner = requireNotNull(LocalViewModelStoreOwner.current)
                remember(owner) { ViewModelProvider(owner, factory)[HomeViewModel::class.java] }
                val localDensity = LocalDensity.current
                SideEffect { density = localDensity.density }
                gridState = rememberLazyGridState()
                // 导航宿主给的底部预留已经包含悬浮底栏和手势条
                CompositionLocalProvider(LocalMiniPlayerHeight provides BottomChromeReserve) {
                    HomeTheme(UiStyle.Clean) {
                        Box(Modifier.fillMaxSize().testTag(HostTag)) {
                            HomeScreen(
                                showContinueCard = false,
                                showTrendingCard = false,
                                showRadarCard = false,
                                showRecommendedCard = true,
                                offlineMode = false,
                                gridState = gridState,
                                radarPlaylistListState = rememberLazyListState(),
                                topAppBarState = rememberTopAppBarState()
                            )
                        }
                    }
                }
            }
        }

        val host = composeRule.onNodeWithTag(HostTag).fetchSemanticsNode().boundsInRoot
        val viewport = composeRule.onNode(hasScrollToIndexAction()).fetchSemanticsNode().boundsInRoot
        assertEquals(
            "首页网格的可见区域要一直延伸到屏幕底边，不能在手势条下方留出一截背景",
            host.bottom,
            viewport.bottom,
            0.5f
        )

        composeRule.runOnIdle { gridState.dispatchRawDelta(100_000f) }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertFalse("夹具必须能滚到底", gridState.canScrollForward) }
        val lastCard = cardBounds(playlists.last().name)
        assertTrue(
            "滚到底时最后一张卡片仍要停在底栏预留区上方",
            lastCard.bottom <= host.bottom - BottomChromeReserve.value * density + 0.5f
        )
    }

    private fun gridPlaylists(count: Int) = List(count) { index ->
        PlaylistSummary(
            id = index + 1L,
            name = "Grid playlist ${index + 1}",
            picUrl = "",
            playCount = 0L,
            trackCount = 1
        )
    }

    private fun homeViewModelFactory(playlists: List<PlaylistSummary>): ViewModelProvider.Factory {
        val state = MutableStateFlow(
            HomeUiState(
                homeSourceReady = true,
                playlistSections = listOf(
                    HomeNeteasePlaylistSectionState(
                        source = NeteaseHomePlaylistSource.PERSONALIZED,
                        section = HomeSectionState(items = playlists)
                    )
                )
            )
        )
        // 只替换会启动网络加载的数据源，页面和普通歌单卡片保持真实渲染
        val viewModel = mock(HomeViewModel::class.java)
        `when`(viewModel.uiState).thenReturn(state)
        return object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
                requireNotNull(modelClass.cast(viewModel))
        }
    }

    @Composable
    private fun HomeTheme(style: UiStyle, content: @Composable () -> Unit) {
        NeriTheme(
            followSystemDark = false,
            forceDark = false,
            dynamicColor = false,
            seedColorHex = "6750A4",
            uiStyle = style,
            animateColors = false,
            content = content
        )
    }

    private fun assertTwoColumnHome(widthDp: Float, density: Float) {
        val playlists = gridPlaylists(count = 6)
        val factory = homeViewModelFactory(playlists)
        val selectedPlaylists = mutableListOf<PlaylistSummary>()
        var actualDensity = 0f
        var actualWindowWidthDp = 0f

        composeRule.setContent {
            if (contentVisible) {
                val owner = requireNotNull(LocalViewModelStoreOwner.current)
                remember(owner) { ViewModelProvider(owner, factory)[HomeViewModel::class.java] }
                val localDensity = LocalDensity.current
                val windowSize = LocalWindowInfo.current.containerSize
                SideEffect {
                    actualDensity = localDensity.density
                    actualWindowWidthDp = windowSize.width / localDensity.density
                }
                HomeTheme(UiStyle.Clean) {
                    Surface(Modifier.fillMaxSize()) {
                        HomeScreen(
                            showContinueCard = false,
                            showTrendingCard = false,
                            showRadarCard = false,
                            showRecommendedCard = true,
                            offlineMode = false,
                            gridState = rememberLazyGridState(),
                            radarPlaylistListState = rememberLazyListState(),
                            topAppBarState = rememberTopAppBarState(),
                            onItemClick = selectedPlaylists::add
                        )
                    }
                }
            }
        }

        composeRule.runOnIdle {
            assertEquals("夹具必须使用指定的像素密度", density, actualDensity, 0.001f)
            assertEquals("夹具必须使用指定的真实窗口宽度", widthDp, actualWindowWidthDp, 0.5f)
        }
        val first = cardBounds(playlists[0].name)
        val second = cardBounds(playlists[1].name)
        assertEquals("窄屏前两张普通歌单卡片应在同一行", first.top, second.top, 1f)
        assertTrue("同一行的卡片应左右排列且不重叠", first.right < second.left)
        assertEquals("两列应均分实际网格宽度", first.width, second.width, 1f)
        val third = cardBounds(playlists[2].name)
        assertTrue("第三张普通卡片应从下一行开始", third.top >= maxOf(first.bottom, second.bottom))
        assertEquals("下一行应回到第一列", first.left, third.left, 1f)

        composeRule.onNodeWithText(playlists[1].name).assertHasClickAction().performClick()
        composeRule.runOnIdle { assertEquals(listOf(playlists[1]), selectedPlaylists) }
    }

    private fun cardBounds(name: String): Rect = composeRule.onNodeWithText(name)
        .assertIsDisplayed().assertHasClickAction().fetchSemanticsNode().boundsInRoot

    private companion object {
        const val HostTag = "home-grid-host"
        val BottomChromeReserve = 112.dp
    }
}
