package moe.ouom.neriplayer.ui.pictures

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.navigation.NavDestination
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.activity.LocalizedAppContent
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.appMainTabItems
import moe.ouom.neriplayer.ui.navigation.AppBottomBarPresentation
import moe.ouom.neriplayer.ui.navigation.AppMiniPlayerPresentation
import moe.ouom.neriplayer.ui.navigation.AppNavigationScaffold
import moe.ouom.neriplayer.ui.playback.visual.mod.ModTextResources
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreScreen
import moe.ouom.neriplayer.ui.screen.tab.home.HomeScreen
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryScreen
import moe.ouom.neriplayer.ui.screen.tab.settings.SettingsAppRule
import moe.ouom.neriplayer.ui.theme.NeriTheme
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.LibraryViewModel
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 三个主标签页连同底部的迷你播放器和底栏，各留默认风格的浅色中文和简洁风格的深色英文 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
@OptIn(ExperimentalMaterial3Api::class)
class TabPicturesTest {
    @get:Rule(order = 0)
    val app = SettingsAppRule()

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var tab by mutableStateOf<Destinations>(Destinations.Home)
    private var style by mutableStateOf(UiStyle.Material)

    @Test
    fun `the tabs of a phone are drawn for comparison`() = draw("phone")

    @Test
    @Config(qualifiers = "sw800dp-w1280dp-h800dp-land-hdpi")
    fun `the tabs of a tablet are drawn for comparison`() {
        draw("tablet")
        rule.onNodeWithTag("appNavigationRail").assertExists()
        rule.onNodeWithTag("appBottomNavigation").assertDoesNotExist()
    }

    private fun draw(screen: String) {
        ViewModelProvider(rule.activity, SampleModels)
            .let { models -> listOf(HomeViewModel::class.java, ExploreViewModel::class.java, LibraryViewModel::class.java).forEach { models[it] } }
        rule.setContent { Tabs() }
        for (shownStyle in listOf(UiStyle.Material, UiStyle.Clean)) {
            for (shown in listOf(Destinations.Home, Destinations.Explore, Destinations.Library)) {
                rule.runOnIdle { style = shownStyle; tab = shown }
                settle()
                val changing = if (shown == Destinations.Home) greeting() else emptyList()
                rule.runOnIdle {
                    PagePictures.save("tab-${shown.route}-$screen-${shownStyle.name}", rule.activity.window.decorView, changing)
                }
            }
        }
    }

    /** 问候语跟着时间和日期走 */
    private fun greeting() = rule.onAllNodes(hasText(" · ", substring = true) and hasText(GREETING, substring = true))
        .fetchSemanticsNodes().map { it.boundsInWindow }

    /** 设置和歌单在后台读，waitForIdle 不会等它 */
    private fun settle() = repeat(3) {
        rule.waitForIdle()
        Thread.sleep(40)
    }

    @Composable
    private fun Tabs() {
        val clean = style == UiStyle.Clean
        CompositionLocalProvider(LocalActivity provides rule.activity, LocalActivityResultRegistryOwner provides rule.activity) {
            LocalizedAppContent(if (clean) LanguageManager.Language.ENGLISH else LanguageManager.Language.CHINESE) {
                val resources = LocalResources.current
                CompositionLocalProvider(LocalResources provides remember(resources) { ModTextResources(resources, SAME_EVERY_TIME) }) {
                    NeriTheme(
                        followSystemDark = false, forceDark = clean, dynamicColor = false, seedColorHex = "885522",
                        uiStyle = style, animateColors = false
                    ) {
                        Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onSurface) {
                            // 用应用自己的外框，底栏、侧栏和播放条放在哪里由它决定
                            Frame { key(tab, style) { Page() } }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Page() = when (tab) {
        Destinations.Home -> HomeScreen(
            usageEntries = TabSamples.opened,
            gridState = rememberLazyGridState(),
            radarPlaylistListState = rememberLazyListState(),
            topAppBarState = rememberTopAppBarState()
        )

        Destinations.Explore -> ExploreScreen(
            gridState = rememberLazyGridState(),
            topAppBarState = rememberTopAppBarState(),
            searchQuery = "",
            onSearchQueryChange = {},
            searchListState = rememberLazyListState(),
            searchScrollContextKey = null,
            onSearchScrollContextKeyChange = {},
            onPlay = {}
        )

        else -> LibraryScreen(
            localListState = rememberLazyListState(),
            favoriteListState = rememberLazyListState(),
            neteaseAlbumState = rememberLazyListState(),
            neteaseListState = rememberLazyListState(),
            youtubeMusicListState = rememberLazyListState(),
            biliListState = rememberLazyListState(),
            qqMusicListState = rememberLazyListState(),
            topAppBarState = rememberTopAppBarState()
        )
    }

    @Composable
    private fun Frame(page: @Composable () -> Unit) {
        val items = appMainTabItems(showHomeTab = true, devModeEnabled = false)
        val destination = remember(tab) { NavDestination("tab").apply { route = tab.route } }
        AppNavigationScaffold(
            bottomBar = AppBottomBarPresentation(
                items = items, currentDestination = { destination }, showNowPlaying = { false },
                offlineMode = false, alwaysUseNewTabStyle = true, backgroundImageUri = null
            ),
            miniPlayer = { AppMiniPlayerPresentation(TabSamples.songs.first(), null, null, "song", "song", enableBlur = false) },
            baseBlurRequested = false,
            snackbarHostState = remember { SnackbarHostState() },
            onMainTabSelected = {},
            onExpandNowPlaying = {}
        ) { page() }
    }

    /** 只替换会联网的数据来源，页面本身是真的 */
    private object SampleModels : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
            val model = mock(modelClass)
            when (model) {
                is HomeViewModel -> `when`(model.uiState).thenReturn(MutableStateFlow(TabSamples.home))
                is ExploreViewModel -> `when`(model.uiState).thenReturn(MutableStateFlow(TabSamples.explore))
                is LibraryViewModel -> `when`(model.uiState).thenReturn(MutableStateFlow(TabSamples.library))
            }
            return model
        }
    }

    private companion object {
        const val GREETING = "Hello"

        /** 大标题每次随机挑一句，问候语按钟点换，统一成一句 */
        val SAME_EVERY_TIME = (listOf("loud", "wave", "call").map { "home_title_brand_$it" } + "app_name").associateWith { "NeriPlayer" } +
            listOf("morning", "noon", "afternoon", "evening", "night", "midnight").associate { "home_greeting_$it" to GREETING }
    }
}
