package moe.ouom.neriplayer.ui.screen

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.performScrollTo
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.model.playback.PlaybackSoundState
import moe.ouom.neriplayer.ui.screen.nowplaying.toolbar.rememberPlaybackAudioPanel
import moe.ouom.neriplayer.ui.screen.nowplaying.toolbar.titleRes
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackToolbarItem
import moe.ouom.neriplayer.ui.screen.nowplaying.toolbar.PlaybackToolbarActions
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPageSwipeDirection
import moe.ouom.neriplayer.ui.screen.nowplaying.nowPlayingLyricsPageAction
import moe.ouom.neriplayer.ui.screen.nowplaying.nowPlayingPageSwipe
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScalePage
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.testutil.FittedTestViewport
import moe.ouom.neriplayer.testutil.assumeComposeHostAvailable
import moe.ouom.neriplayer.testutil.performNativeBack
import moe.ouom.neriplayer.ui.screen.nowplaying.MoreOptionsFontSettings
import moe.ouom.neriplayer.ui.screen.nowplaying.MoreOptionsLyricContent
import moe.ouom.neriplayer.ui.screen.nowplaying.MoreOptionsSheet
import moe.ouom.neriplayer.ui.screen.nowplaying.MoreOptionsSheetNavigation
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.NowPlayingCoverActionToolbar
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.NowPlayingCoverToolbarLayoutSpec
import moe.ouom.neriplayer.ui.viewmodel.NowPlayingViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalSharedTransitionApi::class)
@RunWith(AndroidJUnit4::class)
class NowPlayingLyricsToolbarBehaviorTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val viewModelStore = ViewModelStore()
    private lateinit var viewModel: NowPlayingViewModel
    private val currentPage = mutableIntStateOf(CoverPage)
    private val sheetVisible = mutableStateOf(false)
    private var timerRequests = 0
    private var sheetDismissals = 0

    @Before
    fun setUp() {
        assumeComposeHostAvailable()
        instrumentation.runOnMainSync {
            viewModel = ViewModelProvider(viewModelStore, ViewModelProvider.NewInstanceFactory())[
                NowPlayingViewModel::class.java
            ]
        }
    }

    @After
    fun clearFixture() {
        instrumentation.runOnMainSync {
            sheetVisible.value = false
            viewModelStore.clear()
        }
    }

    @Test
    fun tabletMoreOpensLyricBehaviorAndDoneReturnsToMenu() {
        render(wideLandscape = true)
        openLyricBehavior()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.action_done)).performClick()
        assertBackAtMenu()
    }

    @Test
    fun narrowTabletMoreReturnsToMenuWithoutSwitchingPages() {
        render(wideLandscape = true, width = 400.dp, height = 300.dp)
        openLyricBehavior()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.settings_show_lyric_translation)).performNativeBack()
        assertBackAtMenu()
    }

    @Test
    fun portraitSwipesSwitchPagesWithoutAnExtraButton() {
        render(wideLandscape = false)
        composeRule.onNodeWithTag("nowPlayingLyricsAction").assertDoesNotExist()
        composeRule.onNodeWithTag("pages").performTouchInput { swipeLeft() }
        composeRule.runOnIdle { assertEquals(LyricsPage, currentPage.intValue) }
        composeRule.onNodeWithTag("pages").performTouchInput { swipeRight() }
        composeRule.runOnIdle {
            assertEquals(CoverPage, currentPage.intValue)
            assertFalse(sheetVisible.value)
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun portraitMoreOpensLyricsWithKeyboard() {
        render(wideLandscape = false)
        composeRule.runOnIdle { sheetVisible.value = true }
        val lyrics = composeRule.onNodeWithText(context.getString(CoreCommonR.string.lyrics_title))
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
        val next = composeRule.onNodeWithText(context.getString(CoreCommonR.string.lyrics_adjust_behavior))
        next.performScrollTo().requestFocus()
        next.assertIsFocused().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
        lyrics.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        composeRule.waitUntil(UiTimeoutMs) { !sheetVisible.value && currentPage.intValue == LyricsPage }
        composeRule.runOnIdle { assertEquals(1, sheetDismissals) }
    }

    @Test
    fun tabletLandscapeDoesNotOfferASeparateLyricsPage() {
        render(wideLandscape = true)
        composeRule.runOnIdle { sheetVisible.value = true }
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.lyrics_adjust_behavior)).assertExists()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.lyrics_title)).assertDoesNotExist()
    }

    @Test
    fun hiddenTimerClosesMoreAndCallsTheSameAction() {
        render(wideLandscape = false)
        composeRule.runOnIdle { sheetVisible.value = true }
        // 不在工具栏上的定时器排在面板的常用操作里，只有图标，状态写在无障碍名称里
        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.sleep_timer_running))
            .assertIsDisplayed().performClick()
        composeRule.waitUntil(UiTimeoutMs) { !sheetVisible.value }
        composeRule.runOnIdle {
            assertEquals(1, timerRequests)
            assertEquals(1, sheetDismissals)
        }
    }

    @Test
    fun hiddenAudioActionsOpenTheirPanelAfterMoreCloses() {
        render(wideLandscape = false)
        val entries = listOf(
            PlaybackToolbarItem.SPEED to AppR.string.audio_effects_section_switch_speed,
            PlaybackToolbarItem.AUDIO_EFFECTS to AppR.string.audio_effects_master
        )
        entries.forEach { (item, control) ->
            composeRule.runOnIdle { sheetVisible.value = true }
            composeRule.onNodeWithText(context.getString(item.titleRes)).performScrollTo().performClick()
            composeRule.waitUntil(UiTimeoutMs) { !sheetVisible.value }
            composeRule.onNodeWithText(context.getString(control)).assertIsDisplayed()
            // 更多面板和音效面板交接窗口焦点，返回键必须等音效面板自己拿到焦点再发
            composeRule.onNodeWithText(context.getString(control)).performNativeBack()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(context.getString(control)).assertDoesNotExist()
            // 宿主页面跟着退出或退到后台时面板同样会消失，要分开检查
            assertFalse("返回键只应关闭音效面板", composeRule.activity.isFinishing)
            assertEquals("宿主页面应仍在前台", Lifecycle.State.RESUMED, composeRule.activityRule.scenario.state)
        }
        composeRule.runOnIdle {
            assertEquals(CoverPage, currentPage.intValue)
            assertEquals(2, sheetDismissals)
        }
    }

    private fun render(
        wideLandscape: Boolean,
        width: Dp = if (wideLandscape) 1280.dp else 360.dp,
        height: Dp = if (wideLandscape) 800.dp else 840.dp
    ) {
        val song = SongItem(
            id = -493_101L,
            name = "歌词工具栏测试歌曲",
            artist = "合成艺术家",
            album = "合成专辑",
            albumId = -493_101L,
            durationMs = 60_000L,
            coverUrl = null
        )
        val lyricContent = MoreOptionsLyricContent(
            lyrics = listOf(LyricEntry("合成原文", 0L, 60_000L)),
            translatedLyrics = listOf(LyricEntry("合成译文", 0L, 60_000L)),
            romanizedLyrics = listOf(LyricEntry("gou sei gen bun", 0L, 60_000L)),
            hasTranslation = true,
            hasPhonetic = true
        )
        composeRule.setContent {
            MaterialTheme {
                val actions = PlaybackToolbarActions(
                    items = listOf(PlaybackToolbarItem.ADD, PlaybackToolbarItem.QUEUE),
                    previewNotice = null,
                    sleepTimerActive = { true },
                    onQueue = {}, onSleepTimer = { timerRequests++ }, onVolume = {},
                    onAddToPlaylist = {}, onShare = {}, onHiddenKaraokePanel = {},
                    onAudioPanel = rememberPlaybackAudioPanel(PlaybackSoundState(), enabled = true),
                    onLyrics = null
                )
                FittedTestViewport(width, height) {
                    val forward = currentPage.intValue == CoverPage
                    val pages = Modifier.fillMaxSize().testTag("pages")
                    Box(if (wideLandscape) pages else pages.nowPlayingPageSwipe(
                        Unit, if (forward) NowPlayingPageSwipeDirection.Left else NowPlayingPageSwipeDirection.Right
                    ) { currentPage.intValue = if (forward) LyricsPage else CoverPage }) {
                        SharedTransitionLayout {
                            val shared = this
                            AnimatedContent(currentPage.intValue, label = "pages") { page ->
                                NowPlayingCoverActionToolbar(
                                    spec = NowPlayingCoverToolbarLayoutSpec(wideLandscape, false, true, 24.dp, 48.dp),
                                    activeColor = if (page == CoverPage) Color.Magenta else Color.Blue,
                                    actions = actions,
                                    sharedTransitionScope = shared,
                                    animatedVisibilityScope = this
                                )
                            }
                        }
                        if (sheetVisible.value) {
                            MoreOptionsSheet(
                                viewModel = viewModel,
                                originalSong = song,
                                queue = listOf(song),
                                lyricContent = lyricContent,
                                navigation = MoreOptionsSheetNavigation(
                                    onDismiss = {
                                        sheetDismissals++
                                        sheetVisible.value = false
                                    },
                                    onShowSongDetails = { error("歌词行为入口不能打开歌曲详情") },
                                    onEnterAlbum = { error("歌词行为入口不能进入专辑") },
                                    onNavigateUp = { error("歌词行为入口不能退出播放页") },
                                    onShowQualitySwitch = { error("歌词行为入口不能切换音质") },
                                    onOpenLyrics = nowPlayingLyricsPageAction(
                                        tabletLandscape = wideLandscape,
                                        isLyricsMode = !forward,
                                        hasLyrics = lyricContent.lyrics.isNotEmpty()
                                    ) { currentPage.intValue = if (it) LyricsPage else CoverPage },
                                    toolbar = actions
                                ),
                                snackbarHostState = remember { SnackbarHostState() },
                                fontSettings = MoreOptionsFontSettings(
                                    page = if (currentPage.intValue == LyricsPage) {
                                        LyricFontScalePage.LYRICS
                                    } else {
                                        LyricFontScalePage.COVER
                                    },
                                    scales = LyricFontScales(1f, 1f, 1f, 1f),
                                    onChange = { _, _ -> error("此测试不能保存歌词字号") }
                                ),
                                biliClient = AppContainer.biliClient,
                                currentPlaybackAudioInfo = null,
                                offlineMode = true
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun openLyricBehavior() {
        composeRule.runOnIdle { sheetVisible.value = true }
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.lyrics_adjust_behavior))
            .performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.settings_show_lyric_translation)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.lyrics_translation_use_phonetic)).assertIsDisplayed()
    }

    private fun assertBackAtMenu() {
        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.settings_show_lyric_translation)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.lyrics_adjust_behavior)).assertExists()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.lyrics_adjust_behavior)).performNativeBack()
        composeRule.waitUntil(UiTimeoutMs) { !sheetVisible.value }
        composeRule.runOnIdle {
            assertEquals(CoverPage, currentPage.intValue)
            assertEquals(1, sheetDismissals)
        }
    }

    private companion object {
        const val CoverPage = 0
        const val LyricsPage = 1
        const val UiTimeoutMs = 10_000L
    }
}
