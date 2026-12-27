package moe.ouom.neriplayer.ui.navigation.miniplayer

import android.app.Application
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsDetailScaffold
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import moe.ouom.neriplayer.ui.settings.LocalSettingsHighlight
import moe.ouom.neriplayer.ui.settings.SettingsHighlight
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalMaterial3Api::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-sw360dp-w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MiniPlayerScrollResetTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var reveals = 0

    @Test
    fun rotatingTheScreenBringsTheCardBack() {
        var landscape by mutableStateOf(false)
        composeRule.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply {
                if (landscape) {
                    screenWidthDp = 800
                    screenHeightDp = 360
                }
            }
            CompositionLocalProvider(LocalConfiguration provides configuration) {
                MiniPlayerScrollResetEffect(
                    active = true,
                    showNowPlaying = { false },
                    navigationKey = { "home" },
                    onReveal = { reveals++ }
                )
            }
        }
        val before = composeRule.runOnIdle { reveals }

        composeRule.runOnIdle { landscape = true }
        composeRule.waitForIdle()

        composeRule.runOnIdle { assertEquals(before + 1, reveals) }
    }

    @Test
    fun anotherSearchBringsTheCardBack() {
        var search by mutableStateOf<String?>("NETEASE:SONG:love")
        composeRule.setContent {
            // 搜索条件在组合里算好再传进来，不是状态对象
            val context = search
            CompositionLocalProvider(LocalMiniPlayerScrollReveal provides { reveals++ }) {
                MiniPlayerRevealOnPageChange { context }
            }
        }
        composeRule.runOnIdle { assertEquals(0, reveals) }

        composeRule.runOnIdle { search = null }
        composeRule.waitForIdle()

        composeRule.runOnIdle { assertEquals(1, reveals) }
    }

    @Test
    fun jumpingToASettingFromSearchDoesNotStowTheCard() {
        val state = MiniPlayerScrollVisibilityState({ 28f }, { 16f }, { true })
        var pulse by mutableIntStateOf(0)
        lateinit var listState: LazyListState
        composeRule.setContent {
            NeriTheme(
                followSystemDark = false,
                forceDark = false,
                dynamicColor = false,
                seedColorHex = "885522",
                uiStyle = UiStyle.Material,
                animateColors = false
            ) {
                CompositionLocalProvider(
                    LocalMiniPlayerScrollSceneSuppressor provides state::suppressNextPostScroll,
                    LocalSettingsHighlight provides SettingsHighlight("row".takeIf { pulse > 0 }, pulse) { pulse = 0 }
                ) {
                    Box(Modifier.fillMaxSize().miniPlayerScrollSource(state).testTag("page")) {
                        val list = rememberLazyListState()
                        SideEffect { listState = list }
                        MiuixSettingsDetailScaffold("Lyrics", {}, list, rememberTopAppBarState()) {
                            item {
                                Column {
                                    Spacer(Modifier.height(1200.dp))
                                    Box(Modifier.settingsHighlightTarget("row").fillMaxWidth().height(56.dp))
                                    Spacer(Modifier.height(1200.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        composeRule.runOnIdle { pulse = 1 }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertTrue("要真的滚到了那一行", listState.firstVisibleItemScrollOffset > 100)
            assertEquals(0, pulse)
            assertFalse(state.collapsed)
        }

        // 之后用户自己往下翻，照常收起
        composeRule.onNodeWithTag("page").performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertTrue(state.collapsed) }
    }
}
