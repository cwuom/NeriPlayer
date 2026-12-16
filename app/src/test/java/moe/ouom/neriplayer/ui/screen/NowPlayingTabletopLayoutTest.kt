package moe.ouom.neriplayer.ui.screen

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPortraitLayout
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTabletPortraitLayout
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTabletopFold
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingWideLayout
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingTabletopFold
import moe.ouom.neriplayer.ui.util.TabletopHinge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w900dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NowPlayingTabletopLayoutTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun hingeIsMeasuredFromThePlayerContentTop() {
        val fold = Density(2f).resolveNowPlayingTabletopFold(TabletopHinge(884, 900), contentTopPx = 84)

        assertEquals(NowPlayingTabletopFold(upperHeight = 400.dp, lowerTop = 408.dp), fold)
        assertTrue(fold.splits(availableHeight = 800.dp))
        assertFalse("下半屏放不下控件", fold.splits(availableHeight = 600.dp))
        assertFalse("上半屏放不下封面", fold.splits(availableHeight = 800.dp, coverTop = 300.dp))
    }

    @Test
    fun wideWindowKeepsWatchingAboveAndControlsBelowTheHinge() {
        renderWide(NowPlayingTabletopFold(300.dp, 312.dp))

        assertSplitAt(upperBottom = 300f, lowerTop = 312f)
        assertTrue(bounds("cover").right <= bounds("nowPlayingLyricPane").left)
        assertTrue(bounds("nowPlayingLyricPane").bottom <= frame().top + 301f)
    }

    @Test
    fun wideWindowFallsBackWhenEitherHalfIsTooShort() {
        renderWide(NowPlayingTabletopFold(160.dp, 160.dp))

        composeRule.onNodeWithTag("nowPlayingTabletopLayout").assertDoesNotExist()
        composeRule.onNodeWithTag("nowPlayingPlayerPane").assertExists()
    }

    @Test
    fun portraitTabletUsesTheSameSplitAndCentersTheCoverWithoutLyrics() {
        renderTabletPortrait(lyricsVisible = false)

        assertSplitAt(upperBottom = 400f, lowerTop = 400f)
        composeRule.onNodeWithTag("nowPlayingLyricPane").assertDoesNotExist()
        assertEquals(frame().center.x, bounds("cover").center.x, 1f)
    }

    @Test
    fun portraitTabletPlacesLyricsBesideTheCover() {
        renderTabletPortrait(lyricsVisible = true)

        assertSplitAt(upperBottom = 400f, lowerTop = 400f)
        assertTrue(bounds("cover").right <= bounds("lyrics").left)
        assertTrue(bounds("lyrics").bottom <= frame().top + 401f)
    }

    @Test
    fun portraitTabletWithoutAHingeKeepsTheStackedLayout() {
        renderTabletPortrait(lyricsVisible = true, fold = null)

        composeRule.onNodeWithTag("nowPlayingTabletopLayout").assertDoesNotExist()
        val order = listOf("topBar", "cover", "identity", "lyrics", "progress", "controls", "toolbar")
        order.zipWithNext { above, below ->
            assertTrue("$above 应在 $below 上方", bounds(above).bottom <= bounds(below).top + 1f)
        }
    }

    @Test
    fun portraitPhoneStartsTheTrackAndControlsBelowTheHinge() {
        renderPortrait(NowPlayingTabletopFold(390.dp, 400.dp), withLyrics = true)

        assertSplitAt(upperBottom = 390f, lowerTop = 400f)
        val lyrics = bounds("lyrics")
        assertTrue(lyrics.top >= bounds("controls").bottom - 1f)
        assertTrue(lyrics.bottom <= bounds("toolbar").top + 1f)
        assertEquals("工具栏仍贴着底部", frame().bottom, bounds("toolbar").bottom, 1f)
    }

    @Test
    fun portraitPhoneWithoutRoomBelowTheHingeKeepsTheFlatLayout() {
        renderPortrait(NowPlayingTabletopFold(700.dp, 700.dp), withLyrics = false)

        assertEquals("歌名仍紧跟封面", bounds("cover").bottom, bounds("identity").top, 1f)
        assertEquals(frame().bottom, bounds("toolbar").bottom, 1f)
    }

    private fun assertSplitAt(upperBottom: Float, lowerTop: Float) {
        val frame = frame()
        listOf("topBar", "cover").forEach {
            val child = bounds(it)
            assertTrue("$it 应有实际尺寸: $child", child.width > 0f && child.height > 0f)
            assertTrue("$it 应留在折痕上方: $child", child.top >= frame.top - 1f && child.bottom <= frame.top + upperBottom + 1f)
        }
        listOf("identity", "progress", "controls", "toolbar").forEach {
            val child = bounds(it)
            assertTrue("$it 应完整落在折痕下方: $child",
                child.top >= frame.top + lowerTop - 1f && child.bottom <= frame.bottom + 1f)
        }
    }

    private fun renderWide(fold: NowPlayingTabletopFold) = render(840.dp, 620.dp) {
        NowPlayingWideLayout(
            controlsAtBottom = true,
            progressAtBottom = true,
            topBar = { Slot("topBar", 56.dp) },
            cover = { Cover(it) },
            identity = { Slot("identity", 60.dp) },
            progress = { Slot("progress", 64.dp) },
            controls = { Slot("controls", 60.dp) },
            toolbar = { Slot("toolbar", 58.dp) },
            lyrics = { Box(Modifier.fillMaxSize().testTag("lyrics")) },
            modifier = Modifier.fillMaxSize(),
            phoneLandscape = false,
            phoneTopActions = {},
            fold = fold
        )
    }

    private fun renderTabletPortrait(
        lyricsVisible: Boolean,
        fold: NowPlayingTabletopFold? = NowPlayingTabletopFold(400.dp, 400.dp)
    ) = render(640.dp, 800.dp) {
        NowPlayingTabletPortraitLayout(
            controlsAtBottom = true,
            progressAtBottom = true,
            lyricsVisible = lyricsVisible,
            topBar = { Slot("topBar", 56.dp) },
            cover = { modifier, _ -> Cover(modifier) },
            identity = { Slot("identity", 60.dp) },
            progress = { Slot("progress", 64.dp) },
            controls = { Slot("controls", 60.dp) },
            toolbar = { Slot("toolbar", 58.dp) },
            lyrics = { Box(Modifier.fillMaxSize().testTag("lyrics")) },
            fold = fold
        )
    }

    private fun renderPortrait(fold: NowPlayingTabletopFold, withLyrics: Boolean) = render(360.dp, 800.dp) {
        NowPlayingPortraitLayout(
            modifier = Modifier,
            beforeCoverSpacing = 12.dp,
            topBar = { Slot("topBar", 56.dp) },
            cover = { Cover(Modifier) },
            leadingContent = {
                Slot("identity", 60.dp)
                Slot("progress", 64.dp)
                Slot("controls", 60.dp)
            },
            middleContent = if (withLyrics) {
                { Spacer(Modifier.fillMaxWidth().weight(1f).testTag("lyrics")) }
            } else null,
            trailingContent = { Slot("toolbar", 58.dp) },
            fold = fold
        )
    }

    private fun render(width: Dp, height: Dp, content: @Composable () -> Unit) {
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CompositionLocalProvider(LocalDensity provides Density(1f)) {
                        Box(Modifier.requiredSize(width, height).testTag("viewport")) { content() }
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun frame(): Rect = bounds("viewport")

    private fun bounds(tag: String): Rect {
        val node = composeRule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        val origin = node.positionInRoot
        return Rect(origin.x, origin.y, origin.x + node.size.width, origin.y + node.size.height)
    }

    @Composable
    private fun Cover(modifier: Modifier) {
        BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
            Box(Modifier.size(minOf(maxWidth, maxHeight, 420.dp)).testTag("cover"))
        }
    }

    @Composable
    private fun Slot(tag: String, height: Dp) {
        Box(Modifier.fillMaxWidth().height(height).testTag(tag))
    }
}
