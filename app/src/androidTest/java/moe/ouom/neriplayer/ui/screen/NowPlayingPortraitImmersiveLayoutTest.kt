package moe.ouom.neriplayer.ui.screen

import android.content.res.Configuration
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackToolbarItem
import moe.ouom.neriplayer.data.model.settings.playback.NowPlayingControlPlacement
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackControlLayoutPreferences
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackControlSize
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.dataStore
import moe.ouom.neriplayer.testing.TestComposeActivity
import moe.ouom.neriplayer.testutil.FittedTestViewport
import moe.ouom.neriplayer.testutil.UiFailureDiagnostics
import moe.ouom.neriplayer.testutil.assumeComposeHostAvailable
import moe.ouom.neriplayer.testutil.performNativeBack
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingScreen
import moe.ouom.neriplayer.ui.theme.NeriMotionStyle
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(AndroidJUnit4::class)
class NowPlayingPortraitImmersiveLayoutTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<TestComposeActivity>()

    private var savedPreferences: Preferences? = null
    private var savedCleanMotion = false
    private var visible by mutableStateOf(true)
    private var backCallbacks = 0
    private var audioFixture: File? = null

    @Before
    fun prepareSettings() {
        savedCleanMotion = NeriMotionStyle.clean
        assumeComposeHostAvailable()
        val context = composeRule.activity.applicationContext
        savedPreferences = runBlocking { context.dataStore.data.first() }
        runBlocking {
            SettingsRepository(context).apply {
                setNowPlayingImmersiveMode(true)
                setNowPlayingToolbarDockEnabled(true)
                setNowPlayingToolbarItems(PlaybackToolbarItem.defaults + PlaybackToolbarItem.TIMER)
                setUiDensityScale(1f)
            }
        }
        val audio = File.createTempFile("immersive-controls-", ".wav", context.cacheDir)
        audioFixture = audio
        val pcm = ByteArray(8_000 * 30 * 2)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII)); putInt(36 + pcm.size)
            put("WAVEfmt ".toByteArray(Charsets.US_ASCII)); putInt(16)
            putShort(1); putShort(1); putInt(8_000); putInt(16_000)
            putShort(2); putShort(16)
            put("data".toByteArray(Charsets.US_ASCII)); putInt(pcm.size)
        }.array()
        audio.outputStream().use { it.write(header); it.write(pcm) }
        composeRule.runOnUiThread {
            PlayerManager.release()
            PlayerManager.initialize(composeRule.activity.application)
            PlayerManager.playPlaylist(listOf(SongItem(
                id = -538_181L,
                name = "The Big Black",
                artist = "The Quick Brown Fox",
                album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
                albumId = 0L,
                durationMs = 30_000L,
                coverUrl = null,
                mediaUri = Uri.fromFile(audio).toString(),
                localFilePath = audio.absolutePath
            )), startIndex = 0)
        }
        composeRule.waitUntil(10_000) { PlayerManager.currentSongFlow.value?.id == -538_181L }
        composeRule.runOnUiThread { PlayerManager.pause() }
    }

    @After
    fun restoreSettings() {
        try {
            try {
                composeRule.runOnIdle { visible = false }
                composeRule.waitForIdle()
            } finally {
                savedPreferences?.let { preferences ->
                    val context = composeRule.activity.applicationContext
                    runBlocking {
                        context.dataStore.updateData { preferences }
                        assertEquals(preferences, context.dataStore.data.first())
                    }
                }
            }
        } finally {
            composeRule.runOnUiThread { PlayerManager.release() }
            audioFixture?.let { check(it.delete()) }
            NeriMotionStyle.clean = savedCleanMotion
        }
    }

    @Test
    fun shortPortraitImmersiveCoverKeepsPlaybackAndToolbarActionsReachable() =
        assertActionsReachable(height = 640, fontScale = 1f, placement = NowPlayingControlPlacement.LOWER)

    @Test
    fun shortPortraitImmersiveCoverKeepsBottomProgressAndLargeTextActionsReachable() =
        assertActionsReachable(height = 640, fontScale = 1.3f,
            placement = NowPlayingControlPlacement.BOTTOM_WITH_PROGRESS)

    @Test
    fun tallPortraitImmersiveCoverKeepsItsActionsReachable() =
        assertActionsReachable(height = 800, fontScale = 1f, placement = NowPlayingControlPlacement.LOWER)

    @Test
    fun smallPhoneKeepsBothControlRowsSeparateWithoutScrolling() =
        assertActionsReachable(height = 400, fontScale = 1f, placement = NowPlayingControlPlacement.LOWER,
            width = 300, style = UiStyle.Material, immersive = false)

    @Test
    fun tinyWindowWithLargeTextCanScrollBetweenNavigationAndActions() =
        UiFailureDiagnostics.onFailure("now-playing-tiny-portrait") {
            runBlocking {
                SettingsRepository(composeRule.activity.applicationContext).apply {
                    setNowPlayingImmersiveMode(true)
                    setPlaybackControlLayoutPreferences(PlaybackControlLayoutPreferences(
                        nowPlayingPlacement = NowPlayingControlPlacement.BOTTOM_WITH_PROGRESS,
                        nowPlayingSize = PlaybackControlSize.LARGE))
                }
            }
            render(width = 300, height = 340, fontScale = 2f, style = UiStyle.Clean)
            val viewport = composeRule.onNodeWithTag(ViewportTag, useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
            val queue = button(CoreCommonR.string.playlist_queue)
            val previous = button(CoreCommonR.string.player_previous)
            val back = button(CoreCommonR.string.action_back)
            assertFullyVisible(back, viewport)
            queue.performScrollTo()
            assertFullyVisible(queue, viewport)
            assertFullyVisible(previous, viewport)
            assertTrue(previous.getUnclippedBoundsInRoot().bottom <= queue.getUnclippedBoundsInRoot().top)
            back.performScrollTo()
            assertFullyVisible(back, viewport)
            back.performTouchInput { click() }
            composeRule.runOnIdle { assertEquals(1, backCallbacks) }
        }

    @Test
    fun compactPortraitImmersiveCoverKeepsLargeControlsReachable() =
        assertActionsReachable(height = 480, fontScale = 1.3f, placement = NowPlayingControlPlacement.LOWER,
            style = UiStyle.Material, toggleAtRuntime = true)

    @Test
    fun largeTextImmersiveCoverKeepsBottomProgressAndControlsReachable() =
        assertActionsReachable(height = 568, fontScale = 2f,
            placement = NowPlayingControlPlacement.BOTTOM_WITH_PROGRESS)

    @Test
    fun cleanImmersiveModeCanBeEnabledWithALoadedSongOnAShortPortraitWindow() =
        assertActionsReachable(height = 560, fontScale = 1.3f, placement = NowPlayingControlPlacement.LOWER,
            toggleAtRuntime = true)

    // 3:2 手机刚好高于紧凑竖屏阈值, 放大的默认封面曾把最后测量的底部工具栏压成没有图标的空胶囊
    @Test
    fun shortWidePortraitDefaultCoverKeepsDockedToolbarActionsReachable() =
        assertActionsReachable(height = 640, fontScale = 1f, placement = NowPlayingControlPlacement.LOWER,
            immersive = false, width = 420)

    @Test
    fun shortWidePortraitDefaultCoverKeepsLargeTextActionsReachable() =
        assertActionsReachable(height = 680, fontScale = 1.3f, placement = NowPlayingControlPlacement.LOWER,
            style = UiStyle.Material, immersive = false, width = 420)

    @Test
    fun tallPortraitDefaultCoverKeepsItsWidthBasedSize() {
        val settings = SettingsRepository(composeRule.activity.applicationContext)
        runBlocking { settings.setNowPlayingImmersiveMode(false) }
        // Material 暂停时封面不做收缩, 量到的就是布局给出的边长
        render(height = 800, fontScale = 1f, style = UiStyle.Material)
        val layout = composeRule.onNodeWithTag("nowPlayingPhonePortraitLayout", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val cover = composeRule.onNodeWithTag("nowPlayingPhonePortraitCover", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        // 高度充足时封面仍按内容宽度的 72% 取边长, 不能因为预留控件高度被缩小
        assertEquals((layout.right - layout.left).value * 0.72f, (cover.right - cover.left).value, 1.5f)
    }

    @Test
    fun cleanImmersiveModeLongPressTogglesWithoutSnackbarOrChangingPlayback() {
        val settings = SettingsRepository(composeRule.activity.applicationContext)
        runBlocking { settings.setNowPlayingImmersiveMode(false) }
        render(height = 800, fontScale = 1f, style = UiStyle.Clean)
        val transport = hasContentDescription(label(CoreCommonR.string.player_play)) or
            hasContentDescription(label(CoreCommonR.string.player_pause)) or
            hasContentDescription(label(CoreCommonR.string.player_restore_volume)) or
            hasContentDescription(label(CoreCommonR.string.player_waiting))
        val wasPlaying = PlayerManager.isPlayingFlow.value

        for (enabled in listOf(true, false)) {
            composeRule.onNode(transport and hasClickAction()).performTouchInput { longClick() }
            composeRule.waitUntil(SettingsWriteTimeoutMs) {
                runBlocking { settings.nowPlayingImmersiveModeFlow.first() == enabled }
            }
            composeRule.waitForIdle()
            // 播放页的提示会排队到更多面板挂载 host 后才显示
            button(CoreCommonR.string.nowplaying_more_options).performTouchInput { click() }
            button(CoreCommonR.string.local_song_open_details).assertIsDisplayed()
            composeRule.onNodeWithText(label(CoreCommonR.string.nowplaying_immersive_mode_on))
                .assertDoesNotExist()
            composeRule.onNodeWithText(label(CoreCommonR.string.nowplaying_immersive_mode_off))
                .assertDoesNotExist()
            assertEquals("长按切换沉浸模式不能触发播放或暂停", wasPlaying, PlayerManager.isPlayingFlow.value)
            button(CoreCommonR.string.local_song_open_details).performNativeBack()
            composeRule.onNodeWithContentDescription(label(CoreCommonR.string.local_song_open_details)).assertDoesNotExist()
        }
    }

    @Test
    fun tabletPortraitImmersiveUsesTheLargeCoverInsteadOfAnEmptyLyricsArea() =
        assertTabletImmersiveLayout(width = 800, height = 1_200)

    @Test
    fun shortTabletPortraitImmersiveKeepsCoverAlignedAndControlsApart() =
        assertTabletImmersiveLayout(width = 600, height = 950,
            placement = NowPlayingControlPlacement.BOTTOM_WITH_PROGRESS)

    private fun assertTabletImmersiveLayout(
        width: Int,
        height: Int,
        placement: NowPlayingControlPlacement = NowPlayingControlPlacement.LOWER
    ) =
        UiFailureDiagnostics.onFailure("now-playing-immersive-tablet-${width}x$height-$placement") {
            runBlocking {
                SettingsRepository(composeRule.activity.applicationContext).apply {
                    setNowPlayingImmersiveMode(true)
                    setPlaybackControlLayoutPreferences(PlaybackControlLayoutPreferences(nowPlayingPlacement = placement))
                }
            }
            render(height = height, fontScale = 1f, style = UiStyle.Clean, width = width)

            // 平板竖屏布局会给封面歌词留出整块高度, 沉浸模式隐藏歌词后那块就成了空白
            composeRule.onNodeWithTag("nowPlayingTabletPortraitLayout").assertDoesNotExist()
            val viewport = composeRule.onNodeWithTag(ViewportTag, useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
            val layout = composeRule.onNodeWithTag("nowPlayingImmersivePortraitLayout", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
            val cover = composeRule.onNodeWithTag("nowPlayingImmersiveCover", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
            val layoutWidth = layout.right - layout.left
            assertTrue("沉浸布局应收在平板内容宽度内: $layout", layoutWidth <= 561.dp)
            assertEquals("沉浸布局应水平居中", (layout.left - viewport.left).value,
                (viewport.right - layout.right).value, 2f)
            // 标题、进度和工具栏贴着内容两侧, 封面要和它们对齐
            assertTrue("封面应和内容两侧对齐: cover=$cover layout=$layout",
                cover.right - cover.left >= layoutWidth - 2.dp)

            val playbackButtons = listOf(CoreCommonR.string.player_shuffle, CoreCommonR.string.player_previous,
                CoreCommonR.string.player_next, CoreCommonR.string.player_repeat).map(::button)
            val toolbarButtons = listOf(CoreCommonR.string.playlist_queue, CoreCommonR.string.sleep_timer_short,
                CoreCommonR.string.playlist_add_to).map(::button)
            (playbackButtons + toolbarButtons).forEach { assertFullyVisible(it, viewport) }
            val identityGap = playbackButtons.minOf { it.getUnclippedBoundsInRoot().top } - cover.bottom
            assertTrue("封面和控件之间不应留下歌词空位: gap=$identityGap", identityGap < 240.dp)
            val toolbarGap = toolbarButtons.minOf { it.getUnclippedBoundsInRoot().top } -
                playbackButtons.maxOf { it.getUnclippedBoundsInRoot().bottom }
            assertTrue("播放控件和底部工具栏不能挤在一起: gap=$toolbarGap", toolbarGap >= 16.dp)
        }

    private fun assertActionsReachable(
        height: Int,
        fontScale: Float,
        placement: NowPlayingControlPlacement,
        style: UiStyle = UiStyle.Clean,
        toggleAtRuntime: Boolean = false,
        immersive: Boolean = true,
        width: Int = 360
    ) =
        UiFailureDiagnostics.onFailure(
            "now-playing-${if (immersive) "immersive" else "default"}-${width}x$height-font-$fontScale-$placement"
        ) {
            runBlocking {
                SettingsRepository(composeRule.activity.applicationContext).apply {
                    setNowPlayingImmersiveMode(immersive && !toggleAtRuntime)
                    setPlaybackControlLayoutPreferences(PlaybackControlLayoutPreferences(
                        nowPlayingPlacement = placement, nowPlayingSize = PlaybackControlSize.LARGE))
                }
            }
            render(height, fontScale, style, width)
            val transport = hasContentDescription(label(CoreCommonR.string.player_play)) or
                hasContentDescription(label(CoreCommonR.string.player_pause)) or
                hasContentDescription(label(CoreCommonR.string.player_restore_volume)) or
                hasContentDescription(label(CoreCommonR.string.player_waiting))
            if (toggleAtRuntime) {
                val initialViewport = composeRule.onNodeWithTag(ViewportTag, useUnmergedTree = true)
                    .getUnclippedBoundsInRoot()
                val initialControl = composeRule.onNode(transport and hasClickAction())
                assertFullyVisible(initialControl, initialViewport)
                initialControl.performTouchInput { longClick() }
                composeRule.waitUntil(SettingsWriteTimeoutMs) {
                    runBlocking {
                        SettingsRepository(composeRule.activity.applicationContext).nowPlayingImmersiveModeFlow.first()
                    }
                }
                composeRule.waitForIdle()
            }
            val viewport = composeRule.onNodeWithTag(ViewportTag, useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
            assertEquals(width.toFloat(), (viewport.right - viewport.left).value, 1f)
            assertEquals(height - 48f, (viewport.bottom - viewport.top).value, 1f)

            val playbackButtons = listOf(CoreCommonR.string.player_shuffle, CoreCommonR.string.player_previous,
                CoreCommonR.string.player_next, CoreCommonR.string.player_repeat).map(::button)
            val primary = composeRule.onNode(transport and hasClickAction()).assertHasClickAction().assertIsEnabled()
            (playbackButtons + primary).forEach { assertFullyVisible(it, viewport) }
            val toolbarButtons = listOf(CoreCommonR.string.playlist_queue, CoreCommonR.string.sleep_timer_short,
                CoreCommonR.string.playlist_add_to).map(::button)
            toolbarButtons.forEach { assertFullyVisible(it, viewport) }
            composeRule.onNodeWithTag("nowPlayingLyricsAction").assertDoesNotExist()
            val playbackBottom = (playbackButtons + primary).maxOf { it.getUnclippedBoundsInRoot().bottom }
            val toolbarTop = toolbarButtons.minOf { it.getUnclippedBoundsInRoot().top }
            assertTrue("播放控件不能与底部工具栏重叠: playbackBottom=$playbackBottom toolbarTop=$toolbarTop",
                playbackBottom <= toolbarTop + 1.dp)

            button(CoreCommonR.string.sleep_timer_short).performTouchInput { click() }
            // 弹窗显示后才会接过窗口焦点，返回键必须等弹窗自己的窗口拿到焦点再发
            composeRule.onNodeWithText(label(CoreCommonR.string.sleep_timer_title))
                .assertIsDisplayed().performNativeBack()
            composeRule.waitUntil(5_000L) {
                composeRule.onAllNodesWithText(label(CoreCommonR.string.sleep_timer_title)).fetchSemanticsNodes().isEmpty()
            }
            val back = button(CoreCommonR.string.action_back)
            assertFullyVisible(back, viewport)
            back.performTouchInput { click() }
            composeRule.runOnIdle { assertEquals(1, backCallbacks) }
        }

    private fun render(height: Int, fontScale: Float, style: UiStyle, width: Int = 360) {
        composeRule.setContent {
            if (visible) {
                val configuration = LocalConfiguration.current
                val portrait = remember(configuration, width, height, fontScale) {
                    Configuration(configuration).apply {
                        screenWidthDp = width
                        screenHeightDp = height
                        smallestScreenWidthDp = width
                        orientation = Configuration.ORIENTATION_PORTRAIT
                        uiMode = Configuration.UI_MODE_TYPE_NORMAL
                        this.fontScale = fontScale
                    }
                }
                CompositionLocalProvider(LocalConfiguration provides portrait) {
                    FittedTestViewport(width.dp, height.dp, fontScale = fontScale) {
                        val density = LocalDensity.current
                        val actualWindow = LocalWindowInfo.current
                        val size = with(density) { IntSize(width.dp.roundToPx(), height.dp.roundToPx()) }
                        val window = remember(actualWindow, size, width, height) {
                            object : WindowInfo by actualWindow {
                                override val containerSize = size
                                override val containerDpSize = DpSize(width.dp, height.dp)
                            }
                        }
                        CompositionLocalProvider(LocalWindowInfo provides window) {
                            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false,
                                seedColorHex = "6750A4", uiStyle = style) {
                                // 预留系统栏后再测实际页面，避免宿主设备的 inset 大小影响短屏契约
                                Box(Modifier.fillMaxSize().padding(top = 24.dp, bottom = 24.dp)) {
                                    Box(Modifier.fillMaxSize().testTag(ViewportTag)) {
                                        NowPlayingScreen(
                                            onNavigateUp = { backCallbacks++ },
                                            showLyricsScreen = { false },
                                            onShowLyricsScreenChange = {},
                                            onEnterAlbum = {},
                                            lyricBlurEnabled = false,
                                            lyricBlurAmount = 2.5f,
                                            lyricFontScales = LyricFontScales(1f, 1f, 1f, 1f),
                                            onLyricFontScaleChange = { _, _ -> },
                                            advancedLyricsEnabled = false,
                                            offlineMode = true
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun button(resource: Int): SemanticsNodeInteraction = composeRule.onNode(
        hasContentDescription(label(resource)) and hasClickAction()
    ).assertHasClickAction().assertIsEnabled()

    private fun assertFullyVisible(node: SemanticsNodeInteraction, viewport: DpRect) {
        node.assertIsDisplayed()
        val bounds = node.getUnclippedBoundsInRoot()
        val semanticsNode = node.fetchSemanticsNode()
        val density = semanticsNode.layoutInfo.density
        val minimumHeightPx = with(density) { 40.dp.roundToPx() }
        assertTrue("控件必须有完整触摸高度: density=$density size=${semanticsNode.size} " +
            "minimumHeightPx=$minimumHeightPx bounds=$bounds viewport=$viewport",
            semanticsNode.size.width > 0 && semanticsNode.size.height >= minimumHeightPx)
        assertTrue("控件必须完整位于有效视窗: bounds=$bounds viewport=$viewport",
            bounds.left >= viewport.left - 1.dp && bounds.right <= viewport.right + 1.dp &&
                bounds.top >= viewport.top - 1.dp && bounds.bottom <= viewport.bottom + 1.dp)
    }

    private fun label(resource: Int): String = composeRule.activity.getString(resource)

    private companion object {
        const val ViewportTag = "now-playing-portrait-immersive-viewport"

        // 设置写进磁盘之后才能读到新值，磁盘繁忙时实测一次写入用了 16 秒
        const val SettingsWriteTimeoutMs = 30_000L
    }
}
