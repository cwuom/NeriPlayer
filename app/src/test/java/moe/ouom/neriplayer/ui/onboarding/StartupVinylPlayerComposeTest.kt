package moe.ouom.neriplayer.ui.onboarding

import android.app.Application
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.data.model.settings.playback.NowPlayingStyle
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayBackground
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayTheme
import moe.ouom.neriplayer.ui.screen.tab.settings.SettingsAppRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 「经典唱片」样式的整个播放页：点唱片看歌词，底部只有常用的按键，其余的都不在页面上 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi", shadows = [NoThermalPowerManager::class])
class StartupVinylPlayerComposeTest {
    private val rule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(SettingsAppRule()).around(rule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val source =
        StartupPreviewPlaybackSource(startupPreviewTestSong(), buildStartupPreviewLyrics(listOf("a", "b", "c")))
    private var showLyrics by mutableStateOf(false)

    private fun render() {
        runBlocking { AppContainer.settingsRepo.setNowPlayingStyle(NowPlayingStyle.VINYL) }
        rule.mainClock.autoAdvance = false
        rule.setContent {
            StartupNowPlayingPreviewHost(
                visible = true,
                showLyrics = showLyrics,
                onShowLyricsChange = { showLyrics = it },
                onClose = {},
                source = source,
                cover = null,
                theme = NowPlayingOverlayTheme(false, null, "6750A4", PaletteStyle.TonalSpot, ColorSpec.SpecVersion.SPEC_2021),
                background = NowPlayingOverlayBackground(false, 0f, 0f, false, false),
                lyrics = StartupPreviewLyricPreferences(false, 0f, LyricFontScales(1f, 1f, 1f, 1f), false, false),
                onLyricFontScaleChange = { _, _ -> }
            )
        }
        settle()
    }

    /** 样式会记到下一次打开播放页，别的测试要从封面开始 */
    @After
    fun backToTheCover() {
        runBlocking { AppContainer.settingsRepo.setNowPlayingStyle(NowPlayingStyle.COVER) }
        settle()
    }

    private fun settle() = repeat(4) {
        rule.mainClock.advanceTimeBy(500)
        rule.runOnIdle { }
    }

    private fun tag(name: String) = rule.onNodeWithTag(name, useUnmergedTree = true)

    private fun button(@StringRes title: Int) = rule.onNodeWithContentDescription(context.getString(title), useUnmergedTree = true)

    private fun modeName(): String =
        tag("nowPlayingPlayModeButton").fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    /** 滚到外面去的也算，不裁 */
    private fun keysBottom() = tag("nowPlayingVinylControls").getUnclippedBoundsInRoot().bottom

    private fun pageBottom() = tag("nowPlayingVinylPage").getBoundsInRoot().bottom

    @Test
    fun onlyTheEverydayKeysAreOnThePage() {
        render()
        listOf(CoreCommonR.string.player_mode, CoreCommonR.string.player_previous, CoreCommonR.string.player_next,
            CoreCommonR.string.playlist_queue, CoreCommonR.string.nowplaying_favorite, CoreCommonR.string.nowplaying_more_options
        ).forEach { button(it).assertIsDisplayed() }
        listOf(CoreCommonR.string.karaoke_title, CoreCommonR.string.playlist_add_to, CoreCommonR.string.player_shuffle,
            CoreCommonR.string.player_repeat
        ).forEach { button(it).assertDoesNotExist() }

        button(CoreCommonR.string.playlist_queue).performClick()
        settle()
        val notice = context.getString(AppR.string.onboarding_preview_button_notice, context.getString(CoreCommonR.string.playlist_queue))
        rule.onNodeWithText(notice, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun theRecordIsRoundAndInTheMiddle() {
        render()
        val page = tag("nowPlayingVinylPage").getBoundsInRoot()
        val disc = tag("nowPlayingVinylDisc").getBoundsInRoot()
        val block = tag("nowPlayingVinylControls").getBoundsInRoot()
        assertEquals(disc.width.value, disc.height.value, 0.6f)
        assertEquals((page.left + page.right).value / 2f, (disc.left + disc.right).value / 2f, 0.6f)
        assertTrue("the record fills most of the width: ${disc.width} of ${page.width}", disc.width > page.width * 0.75f)
        assertTrue("the title sits under the record: $disc $block", block.top >= disc.bottom)
        assertTrue("everything fits: $block in $page", block.bottom <= page.bottom)
        val heart = button(CoreCommonR.string.nowplaying_favorite).getBoundsInRoot()
        val queue = button(CoreCommonR.string.playlist_queue).getBoundsInRoot()
        assertTrue("the heart and the queue share an edge: $heart $queue", abs((heart.right - queue.right).value) <= 1f)
    }

    @Test
    fun aTapOnTheRecordOpensTheLyrics() {
        render()
        tag("nowPlayingVinylDisc").performTouchInput { click(center) }
        settle()
        assertTrue(showLyrics)
    }

    @Test
    fun oneKeyGoesThroughEveryPlaybackMode() {
        render()
        assertEquals(context.getString(CoreCommonR.string.player_mode_in_order), modeName())
        val seen = List(4) {
            tag("nowPlayingPlayModeButton").performClick()
            settle()
            modeName()
        }
        val expected = listOf(CoreCommonR.string.playlist_mode_repeat_all, CoreCommonR.string.playlist_mode_repeat_one,
            CoreCommonR.string.player_shuffle, CoreCommonR.string.player_mode_in_order).map(context::getString)
        assertEquals(expected, seen)
        assertEquals(Player.REPEAT_MODE_OFF, source.repeatModeFlow.value)
        assertEquals(false, source.shuffleModeFlow.value)
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun sidewaysTheLyricsAreBesideTheRecordAndTheSameKeysAreThere() {
        render()
        button(CoreCommonR.string.player_mode).assertIsDisplayed()
        button(CoreCommonR.string.playlist_queue).assertIsDisplayed()
        button(CoreCommonR.string.karaoke_title).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "sw800dp-w1280dp-h800dp-land-hdpi")
    fun aTabletShowsTheSameKeys() {
        render()
        button(CoreCommonR.string.player_mode).assertIsDisplayed()
        button(CoreCommonR.string.playlist_queue).assertIsDisplayed()
        button(CoreCommonR.string.karaoke_title).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w320dp-h480dp-xhdpi")
    fun aSmallScreenMakesTheRecordSmallerSoThatEverythingFits() {
        render()
        assertTrue(tag("nowPlayingVinylDisc").getBoundsInRoot().width >= 100.dp)
        assertTrue("${keysBottom()} of ${pageBottom()}", keysBottom() <= pageBottom())
        button(CoreCommonR.string.player_mode).assertIsDisplayed()
    }

    /** 分屏时窗口可能比这还矮，唱片不能再小了，按键就要滚一下才看得到 */
    @Test
    @Config(qualifiers = "w320dp-h300dp-land-xhdpi")
    fun inAVeryShortWindowEveryKeyCanBeReachedByScrolling() {
        render()
        assertTrue(tag("nowPlayingVinylDisc").getBoundsInRoot().width >= 100.dp)
        assertTrue("it does not fit without scrolling: ${keysBottom()} of ${pageBottom()}", keysBottom() > pageBottom() + 20.dp)

        tag("nowPlayingVinylPage").performTouchInput { swipeUp(startY = centerY, endY = top) }
        settle()
        assertTrue("the end of the page is in sight: ${keysBottom()} of ${pageBottom()}", keysBottom() <= pageBottom() + 1.dp)
        listOf(CoreCommonR.string.player_previous, CoreCommonR.string.player_next, CoreCommonR.string.playlist_queue)
            .forEach { button(it).assertIsDisplayed() }
        tag("nowPlayingPlayModeButton").assertIsDisplayed().performClick()
        settle()
        assertEquals(context.getString(CoreCommonR.string.playlist_mode_repeat_all), modeName())
    }
}
