package moe.ouom.neriplayer.ui.onboarding

import android.app.Application
import android.os.PowerManager
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import java.util.concurrent.Executor
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.ui.feedback.NeriSnackbarTestTag
import moe.ouom.neriplayer.ui.pictures.PagePictures
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayBackground
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayTheme
import moe.ouom.neriplayer.ui.screen.tab.settings.SettingsAppRule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowPowerManager

/** 渲染引导里真正的示例播放页，确认顶部和底部的每个按钮点了都有回应 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(
    sdk = [35],
    application = Application::class,
    qualifiers = "w411dp-h891dp-xhdpi",
    shadows = [NoThermalPowerManager::class]
)
class StartupPlayerToolbarComposeTest {
    private val rule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(SettingsAppRule()).around(rule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val source =
        StartupPreviewPlaybackSource(startupPreviewTestSong(), buildStartupPreviewLyrics(listOf("a", "b", "c")))
    private var showLyrics by mutableStateOf(false)
    private lateinit var window: View

    private fun render() {
        // 播放页的动画不会停，等不到界面静止，时钟由测试推进
        rule.mainClock.autoAdvance = false
        rule.setContent {
            window = LocalView.current.rootView
            StartupNowPlayingPreviewHost(
                visible = true,
                showLyrics = showLyrics,
                onShowLyricsChange = { showLyrics = it },
                onClose = {},
                source = source,
                cover = null,
                theme = NowPlayingOverlayTheme(
                    dynamicColorEnabled = false,
                    activeCoverSeedHex = null,
                    seedColorHex = "6750A4",
                    paletteStyle = PaletteStyle.TonalSpot,
                    colorSpec = ColorSpec.SpecVersion.SPEC_2021
                ),
                background = NowPlayingOverlayBackground(
                    blurEnabled = false,
                    blurAmount = 0f,
                    blurDarken = 0f,
                    dynamicEnabled = false,
                    offlineMode = false
                ),
                lyrics = StartupPreviewLyricPreferences(
                    blurEnabled = false,
                    blurAmount = 0f,
                    fontScales = LyricFontScales(1f, 1f, 1f, 1f),
                    advancedEnabled = false,
                    showTranslation = false
                ),
                onLyricFontScaleChange = { _, _ -> }
            )
        }
        rule.mainClock.advanceTimeBy(SETTLE_MS)
    }

    // 播放页外层的防穿透容器会合并子节点，提示出现后只能在未合并的树里查找
    private fun button(title: Int) =
        rule.onNodeWithContentDescription(context.getString(title), useUnmergedTree = true)

    private fun tap(title: Int) {
        button(title).performClick()
        rule.mainClock.advanceTimeBy(SETTLE_MS)
    }

    private fun assertExplains(title: Int) {
        val message = context.getString(AppR.string.onboarding_preview_button_notice, context.getString(title))
        rule.onNodeWithText(message, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun theNoticeLeavesTheToolbarFree() {
        render()
        tap(CoreCommonR.string.playlist_queue)
        val notice = rule.onNodeWithTag(NeriSnackbarTestTag, useUnmergedTree = true).getBoundsInRoot()
        val icon = button(CoreCommonR.string.playlist_queue).getBoundsInRoot()
        assertTrue("提示挡住了工具栏: $notice / $icon", notice.bottom <= icon.top)
    }

    @Test
    fun theLyricsButtonOpensTheLyrics() {
        render()
        assertFalse(showLyrics)
        tap(CoreCommonR.string.lyrics_title)
        assertTrue(showLyrics)
    }

    @Test
    fun theOtherButtonsSayWhenTheyWork() {
        render()
        listOf(
            CoreCommonR.string.playlist_queue,
            CoreCommonR.string.karaoke_title,
            CoreCommonR.string.playlist_add_to,
            CoreCommonR.string.nowplaying_more_options
        ).forEach { title ->
            tap(title)
            assertExplains(title)
        }
        assertFalse(showLyrics)
    }

    @Test
    fun theHeartIsSharedByBothPages() {
        render()
        tap(CoreCommonR.string.nowplaying_favorite)
        assertTrue(source.playlistsFlow.value.isNotEmpty())
        tap(CoreCommonR.string.lyrics_title)
        // 没有弹出“仅本地歌曲不会同步”的确认，歌词页也显示已收藏
        tap(CoreCommonR.string.lyrics_favorited)
        assertTrue(source.playlistsFlow.value.isEmpty())
        button(CoreCommonR.string.lyrics_favorite).assertExists()
        tap(CoreCommonR.string.lyrics_more_options)
        assertExplains(CoreCommonR.string.lyrics_more_options)
    }

    @Test
    fun thePhonePlayerIsDrawnForComparison() = drawBothPages("phone")

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun theSidewaysPlayerIsDrawnForComparison() = drawBothPages("sideways")

    @Test
    @Config(qualifiers = "sw800dp-w1280dp-h800dp-land-hdpi")
    fun theTabletPlayerIsDrawnForComparison() = drawBothPages("tablet")

    private fun drawBothPages(screen: String) {
        render()
        rule.runOnIdle { PagePictures.save("player-cover-$screen", window) }
        showLyrics = true
        rule.mainClock.advanceTimeBy(SETTLE_MS)
        rule.runOnIdle { PagePictures.save("player-lyrics-$screen", window) }
    }

    private companion object {
        const val SETTLE_MS = 1_000L
    }
}

/** Robolectric 没有温控服务，真实播放页注册温度监听时会抛异常 */
@Implements(PowerManager::class)
class NoThermalPowerManager : ShadowPowerManager() {
    @Implementation
    @Suppress("unused", "UNUSED_PARAMETER")
    protected fun addThermalStatusListener(executor: Executor, listener: PowerManager.OnThermalStatusChangedListener) = Unit

    @Implementation
    @Suppress("unused", "UNUSED_PARAMETER")
    protected fun removeThermalStatusListener(listener: PowerManager.OnThermalStatusChangedListener) = Unit
}
