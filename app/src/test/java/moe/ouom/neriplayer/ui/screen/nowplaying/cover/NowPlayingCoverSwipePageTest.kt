package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.ui.onboarding.NoThermalPowerManager
import moe.ouom.neriplayer.ui.onboarding.StartupPreviewPlaybackSource
import moe.ouom.neriplayer.ui.onboarding.buildStartupPreviewLyrics
import moe.ouom.neriplayer.ui.playback.visual.AppNowPlayingOverlay
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayBackground
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayCover
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayTheme
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingScreen
import moe.ouom.neriplayer.ui.screen.tab.settings.SettingsAppRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 整个播放页上的左右滑：封面上是换歌，封面以外往左是歌词，两件事不能一起做 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi", shadows = [NoThermalPowerManager::class])
class NowPlayingCoverSwipePageTest {
    private val rule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(SettingsAppRule()).around(rule)

    private val songs = List(3) { SongItem(it + 1L, "song $it", "artist", "album", 0L, 180_000L, null) }
    private val demo = StartupPreviewPlaybackSource(songs[1], buildStartupPreviewLyrics(listOf("a", "b", "c")))
    private val stepped = mutableListOf<Boolean>()
    private val source = object : NowPlayingPlaybackSource by demo {
        override val currentQueueFlow: StateFlow<List<SongItem>> = MutableStateFlow(songs)
        override fun hasSongBeside(song: SongItem, distance: Int) = true
        override fun next() { stepped += true }
        override fun previous() { stepped += false }
    }
    private var lyricsShown by mutableStateOf(false)
    private var closed = 0

    private fun render(playback: NowPlayingPlaybackSource = source) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppNowPlayingOverlay(
                shown = { true },
                cover = NowPlayingOverlayCover(null, "song", songs[1], 0),
                queueFlow = playback.currentQueueFlow,
                theme = NowPlayingOverlayTheme(false, null, "6750A4", PaletteStyle.TonalSpot, ColorSpec.SpecVersion.SPEC_2021),
                background = NowPlayingOverlayBackground(false, 0f, 0f, false, false),
                onVisibilityChanged = {}, onClose = {}
            ) {
                CompositionLocalProvider(LocalNowPlayingPlaybackSource provides playback) {
                    NowPlayingScreen(
                        onNavigateUp = { closed++ }, showLyricsScreen = { lyricsShown }, onShowLyricsScreenChange = { lyricsShown = it },
                        onEnterAlbum = {}, lyricBlurEnabled = false, lyricBlurAmount = 0f, lyricFontScales = LyricFontScales(1f, 1f, 1f, 1f),
                        onLyricFontScaleChange = { _, _ -> }, advancedLyricsEnabled = false, showCoverSourceBadge = false, showLyricTranslation = false
                    )
                }
            }
        }
        settle()
    }

    private fun settle() = repeat(4) {
        rule.mainClock.advanceTimeBy(500)
        rule.runOnIdle { }
    }

    private fun cover() = rule.onNodeWithTag("nowPlayingPhonePortraitCover", useUnmergedTree = true)

    private fun swipeCover(left: Boolean) {
        cover().performTouchInput { swipe(center, center + Offset((if (left) -150.dp else 150.dp).toPx(), 0f), durationMillis = 150) }
        settle()
    }

    @Test
    fun swipingTheCoverChangesTheSongAndNothingElse() {
        render()
        swipeCover(left = true)
        swipeCover(left = false)
        assertEquals(listOf(true, false), stepped)
        assertFalse("the lyrics stay closed", lyricsShown)
        assertEquals("the player stays open", 0, closed)
    }

    @Test
    fun aSwipeUnderTheCoverStillOpensTheLyrics() {
        render()
        val bottom = cover().getBoundsInRoot().bottom
        rule.onRoot().performTouchInput {
            val start = Offset(centerX + 60.dp.toPx(), bottom.toPx() + 40.dp.toPx())
            swipe(start, start - Offset(150.dp.toPx(), 0f), durationMillis = 150)
        }
        settle()
        assertTrue(lyricsShown)
        assertTrue(stepped.isEmpty())
    }

    @Test
    fun pullingTheCoverDownStillClosesThePlayer() {
        render()
        cover().performTouchInput { swipe(center, center + Offset(0f, 300.dp.toPx()), durationMillis = 100) }
        settle()
        assertTrue(closed > 0)
        assertTrue(stepped.isEmpty())
    }

    /** 单手往下拉时手指会斜着走，不能变成换歌，也不能顺手打开歌词 */
    @Test
    fun pullingTheCoverDownAtASlantOnlyClosesThePlayer() {
        render()
        for (sideways in listOf((-110).dp, 110.dp)) {
            closed = 0
            cover().performTouchInput { swipe(center, center + Offset(sideways.toPx(), 300.dp.toPx()), durationMillis = 100) }
            settle()
            assertTrue("$sideways: the player closes", closed > 0)
            assertTrue("$sideways: the song stays: $stepped", stepped.isEmpty())
            assertFalse("$sideways: the lyrics stay closed", lyricsShown)
        }
    }

    @Test
    fun aSlantedPullUnderTheCoverDoesNotOpenTheLyrics() {
        render()
        val bottom = cover().getBoundsInRoot().bottom
        rule.onRoot().performTouchInput {
            val start = Offset(centerX + 60.dp.toPx(), bottom.toPx() + 40.dp.toPx())
            swipe(start, start + Offset((-110).dp.toPx(), 250.dp.toPx()), durationMillis = 100)
        }
        settle()
        assertTrue(closed > 0)
        assertFalse(lyricsShown)
        assertTrue(stepped.isEmpty())
    }

    /** 引导里的示例只有一首歌，和真的队列没有关系：封面拉一下就弹回来 */
    @Test
    fun theOnlySongOfTheDemoSpringsBack() {
        assertFalse(demo.hasSongBeside(songs[1], 1) || demo.hasSongBeside(songs[1], -1))
        render(demo)
        val before = demo.playbackPositionFlow.value
        swipeCover(left = true)
        assertFalse(lyricsShown)
        assertEquals("next was not asked for", before, demo.playbackPositionFlow.value)
    }
}
