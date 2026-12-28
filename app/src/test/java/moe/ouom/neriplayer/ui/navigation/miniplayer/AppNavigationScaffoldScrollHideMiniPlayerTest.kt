package moe.ouom.neriplayer.ui.navigation.miniplayer

import android.app.Application
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.animation.LocalSharedCoverFlight
import moe.ouom.neriplayer.ui.animation.SharedCoverFlightState
import moe.ouom.neriplayer.ui.component.playlist.selection.LocalRaisedSelectionTrays
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionTrayLift
import moe.ouom.neriplayer.ui.navigation.AppBottomBarPresentation
import moe.ouom.neriplayer.ui.navigation.AppMiniPlayerPresentation
import moe.ouom.neriplayer.ui.navigation.AppNavigationScaffold
import moe.ouom.neriplayer.ui.navigation.LocalAppDragBounds
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.screen.host.rememberHostPredictiveBackTransition
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-sw360dp-w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppNavigationScaffoldScrollHideMiniPlayerTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private var autoHideOnScroll by mutableStateOf(false)
    private var showNowPlaying by mutableStateOf(false)
    private var navigationKey by mutableStateOf<Any?>("entry-1")
    private var sceneBlocked by mutableStateOf(false)
    private var hostDetailSelected by mutableStateOf(false)
    private var emptyPage by mutableStateOf(false)
    private var uiStyle by mutableStateOf(UiStyle.Material)
    private val trayRise = mutableFloatStateOf(0f)
    private var navigationKeyReads = 0
    private val coverFlight = SharedCoverFlightState()
    private lateinit var composeView: View
    private var observedMiniPlayerHeight: Dp = 0.dp
    private var observedMiniPlayerBounds: Rect? = null
    private var observedTabBarBounds: Rect? = null
    private var revealAction: (() -> Unit)? = null
    private lateinit var observedListState: LazyListState

    @Test
    fun disabledOptionKeepsMiniPlayerVisibleWhileScrollingDown() {
        autoHideOnScroll = false
        showScrollableScaffold()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()

        scrollListDown()

        composeRule.runOnIdle { assertTrue(observedListState.firstVisibleItemIndex > 0) }
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals("开关关闭时不应订阅页面切换", 0, navigationKeyReads)
            assertNull(revealAction)
        }
    }

    @Test
    fun nowPlayingStillOpensFromTheRestingPlaceAfterTheCardWasStowed() {
        autoHideOnScroll = true
        showScrollableScaffold()
        val resting = composeRule.runOnIdle {
            checkNotNull(coverFlight.miniPlayerContainerBounds) to checkNotNull(coverFlight.miniCoverBounds)
        }

        scrollListDown()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsNotDisplayed()
        composeRule.runOnIdle {
            assertEquals(resting.first, coverFlight.miniPlayerContainerBounds)
            assertEquals(resting.second, coverFlight.miniCoverBounds)
        }

        scrollListUp()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(resting.first, coverFlight.miniPlayerContainerBounds)
            assertEquals(resting.second, coverFlight.miniCoverBounds)
        }
    }

    @Test
    fun scrollingInsideATextFieldWhileTheKeyboardIsOpenDoesNotStowTheCard() {
        autoHideOnScroll = true
        uiStyle = UiStyle.Clean
        showScrollableScaffold()

        // 简洁样式下卡片给键盘让位；这时滚动输入框里的文字，收起键盘后卡片仍要回来
        dispatchImeVisibility(true)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsNotDisplayed()
        scrollListDown()
        composeRule.runOnIdle { assertTrue(observedListState.firstVisibleItemIndex > 0) }

        dispatchImeVisibility(false)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()
    }

    @Test
    fun enabledOptionHidesOnScrollDownShowsOnScrollUpAndKeepsPageReserveStable() {
        autoHideOnScroll = true
        showScrollableScaffold()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()
        val initialHeight = composeRule.runOnIdle { observedMiniPlayerHeight }
        composeRule.runOnIdle {
            assertNotNull(observedMiniPlayerBounds)
            assertNotNull(observedTabBarBounds)
        }

        // 向下滚动页面内容（手指上滑）→ 收起卡片，页面底部预留不变，迷你播放器拖拽目标清空但底栏保留
        scrollListDown()

        composeRule.runOnIdle { assertTrue(observedListState.firstVisibleItemIndex > 0) }
        composeRule.onNodeWithTag("appMiniPlayer").assertIsNotDisplayed()
        composeRule.runOnIdle {
            assertEquals(initialHeight, observedMiniPlayerHeight)
            assertNull(observedMiniPlayerBounds)
            assertNotNull(observedTabBarBounds)
        }

        // 向上滚动页面内容（手指下滑）→ 重新弹出卡片
        scrollListUp()

        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(initialHeight, observedMiniPlayerHeight)
            assertNotNull(observedMiniPlayerBounds)
        }
    }

    @Test
    fun tabTapDisablingSettingNowPlayingAndRevealActionRestoreMiniPlayer() {
        autoHideOnScroll = true
        showScrollableScaffold()

        // 1. 点击底栏 Tab（含切页/重选）恢复显示
        scrollListDown()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsNotDisplayed()
        composeRule.onNodeWithText(application.getString(Destinations.Library.labelResId)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()

        // 2. 展开再关闭播放页后恢复显示
        scrollListDown()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsNotDisplayed()
        composeRule.runOnIdle { showNowPlaying = true }
        composeRule.waitForIdle()
        composeRule.runOnIdle { showNowPlaying = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()

        // 3. 通过标题栏回顶回调恢复显示
        scrollListDown()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsNotDisplayed()
        composeRule.runOnIdle { revealAction?.invoke() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()

        // 4. 关闭设置开关立即恢复显示
        scrollListDown()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsNotDisplayed()
        composeRule.runOnIdle { autoHideOnScroll = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()
    }

    @Test
    fun scrollStowAnimatesCardDownwardBeforeDisappearing() {
        autoHideOnScroll = true
        showScrollableScaffold()
        val initialBounds = composeRule.onNodeWithTag("appMiniPlayer").fetchSemanticsNode().boundsInRoot

        composeRule.mainClock.autoAdvance = false
        try {
            // 短时长快速上划（80ms），触发后立即推进 80ms 采样收纳动画中段
            composeRule.onNodeWithTag("scrollList").performTouchInput {
                swipeUp(startY = centerY, endY = top + 40f, durationMillis = 80L)
            }
            composeRule.mainClock.advanceTimeBy(80L)
            composeRule.waitForIdle()
            val midBounds = composeRule.onNodeWithTag("appMiniPlayer").fetchSemanticsNode().boundsInRoot
            assertTrue(
                "收纳动画中途应向底边折收下移且仍在视口内: initial=$initialBounds, mid=$midBounds",
                midBounds.top > initialBounds.top + 8f && midBounds.height > 0f
            )

            composeRule.mainClock.advanceTimeBy(350L)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("appMiniPlayer").assertIsNotDisplayed()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun shortNonScrollableListDoesNotCollapseMiniPlayer() {
        autoHideOnScroll = true
        showScrollableScaffold(itemCount = 2)
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()

        scrollListDown()

        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()
    }

    @Test
    fun draggingAnEmptyPageDownRestoresMiniPlayer() {
        autoHideOnScroll = true
        showScrollableScaffold()
        scrollListDown()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsNotDisplayed()

        // 同一页换成没有滚动内容的空状态，例如重新搜索后没有结果
        composeRule.runOnIdle { emptyPage = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsNotDisplayed()

        composeRule.onNodeWithTag("emptyPage").performTouchInput { swipeUp(startY = centerY, endY = top + 40f) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsNotDisplayed()

        composeRule.onNodeWithTag("emptyPage").performTouchInput { swipeDown(startY = top + 40f, endY = centerY) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()

        // 没有滚动内容的页面不会收起卡片
        composeRule.onNodeWithTag("emptyPage").performTouchInput { swipeUp(startY = centerY, endY = top + 40f) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()
    }

    @Test
    fun raisedSelectionTrayBringsTheCardBackAndKeepsItUntilTheTrayIsGone() {
        autoHideOnScroll = true
        showScrollableScaffold()
        scrollListDown()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsNotDisplayed()

        // 选中第一首歌，托盘停在卡片上面，卡片要先回来
        composeRule.runOnIdle { trayRise.floatValue = 1f }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()

        // 选歌时往下翻，托盘不动，它下面的卡片也不动
        val before = composeRule.runOnIdle { observedListState.firstVisibleItemIndex }
        scrollListDown()
        composeRule.runOnIdle { assertTrue(observedListState.firstVisibleItemIndex > before) }
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()

        composeRule.runOnIdle { trayRise.floatValue = 0f }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()
        scrollListDown()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsNotDisplayed()
    }

    @Test
    fun navigationKeyAndHostTransitionRestoreMiniPlayerWhileBlockedSceneCannotCollapse() {
        autoHideOnScroll = true
        navigationKey = "mod_entry_1"
        sceneBlocked = false
        hostDetailSelected = false
        showScrollableScaffold()

        // 1. 同一路由模板下切换 back-stack entry 身份（如 mod_page/{link} 连续跳转）应恢复卡片
        scrollListDown()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsNotDisplayed()
        composeRule.runOnIdle { navigationKey = "mod_entry_2" }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()

        // 2. 宿主内详情进入与返回（如 LibraryHostScreen.selected 变化）应恢复卡片
        scrollListDown()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsNotDisplayed()
        composeRule.runOnIdle { hostDetailSelected = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()

        scrollListDown()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsNotDisplayed()
        composeRule.runOnIdle { hostDetailSelected = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()

        // 3. 处于退场/非活跃屏蔽态的场景产生滚动时，不得再次收起底部播放卡片
        composeRule.runOnIdle { sceneBlocked = true }
        composeRule.waitForIdle()
        scrollListDown()
        composeRule.onNodeWithTag("appMiniPlayer").assertIsDisplayed()
    }

    private fun scrollListDown() {
        // 避开底部迷你播放器区域，从列表可视中部向上划动（向下浏览内容）
        composeRule.onNodeWithTag("scrollList").performTouchInput {
            swipeUp(startY = centerY, endY = top + 40f)
        }
        composeRule.waitForIdle()
    }

    private fun scrollListUp() {
        composeRule.onNodeWithTag("scrollList").performTouchInput {
            swipeDown(startY = top + 40f, endY = centerY)
        }
        composeRule.waitForIdle()
    }

    private fun dispatchImeVisibility(visible: Boolean) = composeRule.runOnIdle {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), if (visible) Insets.of(0, 0, 0, 300) else Insets.NONE)
            .setVisible(WindowInsetsCompat.Type.ime(), visible)
            .build()
        ViewCompat.dispatchApplyWindowInsets(composeView, insets)
    }

    private fun showScrollableScaffold(itemCount: Int = 160) {
        composeRule.setContent {
            NeriTheme(
                followSystemDark = false,
                forceDark = false,
                dynamicColor = false,
                seedColorHex = "885522",
                uiStyle = uiStyle,
                animateColors = false
            ) {
                val view = LocalView.current
                SideEffect { composeView = view }
                CompositionLocalProvider(LocalSharedCoverFlight provides coverFlight) {
                AppNavigationScaffold(
                    bottomBar = AppBottomBarPresentation(
                        items = listOf(
                            Destinations.Home to Icons.Outlined.Home,
                            Destinations.Library to Icons.Outlined.LibraryMusic
                        ),
                        currentDestination = { null },
                        showNowPlaying = { showNowPlaying },
                        offlineMode = false,
                        alwaysUseNewTabStyle = false,
                        backgroundImageUri = null,
                        currentNavigationKey = {
                            navigationKeyReads++
                            navigationKey
                        }
                    ),
                    miniPlayer = {
                        AppMiniPlayerPresentation(
                            song = SongItem(1L, "Track", "Artist", "Album", 1L, 120_000L, null),
                            coverUrl = null,
                            visualCoverUrl = null,
                            songVisualKey = "track-1",
                            visualCoverSongKey = "track-1",
                            enableBlur = false,
                            autoHideOnScroll = autoHideOnScroll
                        )
                    },
                    baseBlurRequested = false,
                    snackbarHostState = remember { SnackbarHostState() },
                    onMainTabSelected = {},
                    onExpandNowPlaying = {}
                ) {
                    LocalRaisedSelectionTrays.current.Register(remember { SelectionTrayLift(trayRise) })
                    val miniPlayerHeight = LocalMiniPlayerHeight.current
                    val bounds = LocalAppDragBounds.current.value
                    val reveal = LocalMiniPlayerScrollReveal.current
                    val listState = rememberLazyListState()
                    rememberHostPredictiveBackTransition(
                        targetState = hostDetailSelected,
                        backEnabled = hostDetailSelected,
                        backTargetState = false,
                        onBack = { hostDetailSelected = false },
                        label = "test_host_switch"
                    )
                    SideEffect {
                        observedMiniPlayerHeight = miniPlayerHeight
                        observedMiniPlayerBounds = bounds.miniPlayer
                        observedTabBarBounds = bounds.bottomTabBar
                        revealAction = reveal
                        observedListState = listState
                    }
                    if (emptyPage) {
                        Box(Modifier.fillMaxSize().testTag("emptyPage"))
                    } else LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .suppressInactiveMiniPlayerScroll(sceneBlocked)
                            .testTag("scrollList"),
                        contentPadding = PaddingValues(bottom = miniPlayerHeight)
                    ) {
                        items(itemCount) { index ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(64.dp)
                            ) {
                                Text("Row $index")
                            }
                        }
                    }
                }
                }
            }
        }
        composeRule.waitForIdle()
    }
}
