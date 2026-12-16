package moe.ouom.neriplayer.ui.screen

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTabletopFold
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTabletopGrid
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTabletopLayout
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTrackIdentityLayout
import moe.ouom.neriplayer.ui.screen.nowplaying.nowPlayingPlayKey
import moe.ouom.neriplayer.ui.screen.nowplaying.nowPlayingSkipKey
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingTabletopControlSizes
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingTabletopFold
import moe.ouom.neriplayer.ui.screen.nowplaying.shouldShowNowPlayingTabletopLyrics
import moe.ouom.neriplayer.ui.util.TabletopHinge
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    private var identityLayout: NowPlayingTrackIdentityLayout? = null

    @Test
    fun hingeIsMeasuredFromThePlayerContentTop() {
        val fold = Density(2f).resolveNowPlayingTabletopFold(
            TabletopHinge(884, 900), contentTopPx = 84, contentBottomPx = 1700
        )

        assertEquals(NowPlayingTabletopFold(upperHeight = 400.dp, lowerTop = 408.dp), fold)
    }

    @Test
    fun windowIsNotSplitWhenEitherHalfIsTooShort() {
        fun resolve(hinge: Int) = Density(1f).resolveNowPlayingTabletopFold(
            TabletopHinge(hinge, hinge), contentTopPx = 40, contentBottomPx = 700
        )

        assertNull("上半屏放不下封面", resolve(hinge = 239))
        assertNull("下半屏放不下控件", resolve(hinge = 461))
        assertEquals(NowPlayingTabletopFold(200.dp, 200.dp), resolve(hinge = 240))
        assertEquals(NowPlayingTabletopFold(420.dp, 420.dp), resolve(hinge = 460))
    }

    @Test
    fun lyricsFollowTheCoverLyricsSwitchExceptInLandscape() {
        assertTrue(shouldShowNowPlayingTabletopLyrics(true, false, immersiveMode = false, hasLyrics = true))
        assertTrue(shouldShowNowPlayingTabletopLyrics(false, true, immersiveMode = false, hasLyrics = true))
        assertFalse(shouldShowNowPlayingTabletopLyrics(false, false, immersiveMode = false, hasLyrics = true))
        assertFalse(shouldShowNowPlayingTabletopLyrics(true, true, immersiveMode = true, hasLyrics = true))
        assertFalse(shouldShowNowPlayingTabletopLyrics(true, true, immersiveMode = false, hasLyrics = false))
    }

    @Test
    fun controlsGrowWithTheConsoleWithoutOverlapping() {
        listOf(300.dp, 371.dp, 637.dp, 1200.dp).forEach { width ->
            val sizes = resolveNowPlayingTabletopControlSizes(width)
            assertTrue("$width", (sizes.primaryButtonSize + sizes.secondaryButtonSize) / 2 <= width / 5 * 0.9f)
            assertTrue("$width", sizes.primaryButtonSize > sizes.secondaryButtonSize)
        }
        assertEquals(92.dp, resolveNowPlayingTabletopControlSizes(637.dp).primaryButtonSize)
        assertEquals(64.dp, resolveNowPlayingTabletopControlSizes(637.dp).secondaryButtonSize)
    }

    @Test
    fun gridCentersDifferentSizesOnTheSameColumns() {
        val transport = intArrayOf(64, 64, 92, 64, 64)
        val expected = listOf(50, 150, 250, 350, 450)

        assertEquals(expected, centers(transport, LayoutDirection.Ltr))
        assertEquals(expected, centers(IntArray(5) { 48 }, LayoutDirection.Ltr))
        assertEquals(expected.reversed(), centers(transport, LayoutDirection.Rtl))
    }

    @Test
    fun gridFallsBackToEvenGapsWhenColumnsAreTooNarrow() {
        val sizes = intArrayOf(80, 80, 140, 80, 80)
        val positions = arrange(sizes, LayoutDirection.Ltr)

        assertArrayEquals(intArrayOf(0, 90, 180, 330, 420), positions)
    }

    @Test
    fun transportKeysFillTheirColumnsOnlyWhenHalfFolded() {
        render(700.dp, 840.dp) {
            Column {
                listOf(0.dp, 120.dp, 60.dp).forEach { slot ->
                    Box(Modifier.nowPlayingPlayKey(80.dp, slot).testTag("play${slot.value.toInt()}"))
                    Box(Modifier.nowPlayingSkipKey(64.dp, slot).testTag("skip${slot.value.toInt()}"))
                }
            }
        }

        assertEquals("普通版式保持正方形", Size(80f, 80f), bounds("play0").size)
        assertEquals(Size(64f, 64f), bounds("skip0").size)
        assertEquals(Size(114f, 80f), bounds("play120").size)
        assertEquals(Size(96f, 64f), bounds("skip120").size)
        assertEquals("窄格子里不会比高度更窄", Size(80f, 80f), bounds("play60").size)
        assertEquals(Size(64f, 64f), bounds("skip60").size)
    }

    @Test
    fun gridKeepsTransportAndToolbarAlignedOnScreen() {
        render(700.dp, 840.dp) {
            TabletopSlots(
                NowPlayingTabletopFold(380.dp, 380.dp),
                controls = { GridRow("transport", listOf(64.dp, 64.dp, 92.dp, 64.dp, 64.dp)) },
                toolbar = { GridRow("action", List(5) { 48.dp }) }
            )
        }

        repeat(5) { assertEquals(bounds("transport$it").center.x, bounds("action$it").center.x, 1f) }
        assertEquals(frame().center.x, bounds("transport2").center.x, 1f)
    }

    @Test
    fun stageAlignsTitleAndLyricsWithTheCoverEdges() {
        renderTabletop(700.dp, 840.dp, NowPlayingTabletopFold(380.dp, 396.dp))

        assertStageAbove(380f)
        assertConsoleBelow(396f, "progress", "controls", "toolbar")
        val cover = bounds("cover")
        val title = bounds("identity")
        val lyrics = bounds("lyrics")
        assertEquals(cover.width, cover.height, 1f)
        assertTrue(cover.right < title.left)
        assertEquals("歌名让出歌词行自带的留白", lyrics.left + 16f, title.left, 1f)
        assertEquals("歌词是主角, 歌名用小一号", NowPlayingTrackIdentityLayout.Compact, identityLayout)
        assertEquals("歌名顶住封面上沿", cover.top, title.top, 1f)
        assertEquals("歌词淡出到折痕边", frame().top + 380f, lyrics.bottom, 1f)
        assertTrue(cover.bottom < lyrics.bottom)
        assertEquals("进度条和封面同一条左沿", cover.left, bounds("progress").left, 1f)
        assertEquals("进度条和歌词同一条右沿", lyrics.right, bounds("progress").right, 1f)
    }

    @Test
    fun stageCentersTheTitleBesideTheCoverWithoutLyrics() {
        renderTabletop(840.dp, 700.dp, NowPlayingTabletopFold(310.dp, 310.dp), withLyrics = false)

        assertStageAbove(310f)
        composeRule.onNodeWithTag("nowPlayingLyricPane").assertDoesNotExist()
        assertTrue(bounds("cover").right < bounds("identity").left)
        assertEquals(bounds("cover").center.y, bounds("identity").center.y, 1f)
        assertEquals(NowPlayingTrackIdentityLayout.LargeCover, identityLayout)
    }

    @Test
    fun narrowWindowFillsTheStageWithTheCoverAndMovesTheTitleDown() {
        renderTabletop(371.dp, 940.dp, NowPlayingTabletopFold(458.dp, 458.dp))

        assertStageAbove(458f)
        assertConsoleBelow(458f, "identity", "progress", "controls", "toolbar")
        composeRule.onNodeWithTag("lyrics").assertDoesNotExist()
        assertEquals(frame().center.x, bounds("cover").center.x, 1f)
        assertTrue("封面应占满窄屏宽度", bounds("cover").width > frame().width * 0.9f)
        assertEquals("封面居中时歌名也居中", NowPlayingTrackIdentityLayout.Expanded, identityLayout)
    }

    private fun centers(sizes: IntArray, direction: LayoutDirection): List<Int> =
        arrange(sizes, direction).mapIndexed { index, position -> position + sizes[index] / 2 }

    private fun arrange(sizes: IntArray, direction: LayoutDirection): IntArray = IntArray(sizes.size).also {
        with(NowPlayingTabletopGrid) { Density(1f).arrange(500, sizes, direction, it) }
    }

    private fun assertStageAbove(hinge: Float) = listOf("topBar", "cover").forEach {
        val child = bounds(it)
        assertTrue("$it 应有实际尺寸: $child", child.width > 0f && child.height > 0f)
        assertTrue("$it 应留在折痕上方: $child", child.top >= frame().top - 1f && child.bottom <= frame().top + hinge + 1f)
    }

    private fun assertConsoleBelow(hinge: Float, vararg tags: String) {
        val children = tags.map { bounds(it) }
        assertTrue("控件应从折痕下方开始", children.first().top >= frame().top + hinge - 1f)
        assertTrue("控件应完整可见", children.last().bottom <= frame().bottom + 1f)
        children.zipWithNext { above, below -> assertTrue(above.bottom <= below.top + 1f) }
    }

    private fun renderTabletop(width: Dp, height: Dp, fold: NowPlayingTabletopFold, withLyrics: Boolean = true) =
        render(width, height) {
            TabletopSlots(
                fold,
                controls = { Slot("controls", 92.dp) },
                toolbar = { Slot("toolbar", 48.dp) },
                lyricsVisible = withLyrics
            )
        }

    @Composable
    private fun TabletopSlots(
        fold: NowPlayingTabletopFold,
        controls: @Composable () -> Unit,
        toolbar: @Composable () -> Unit,
        lyricsVisible: Boolean = true
    ) = NowPlayingTabletopLayout(
        fold = fold,
        topBar = { Slot("topBar", 56.dp) },
        cover = { modifier, size -> Cover(modifier, size) },
        identity = { layout ->
            SideEffect { identityLayout = layout }
            Slot("identity", 60.dp)
        },
        progress = { Slot("progress", 48.dp) },
        controls = controls,
        toolbar = toolbar,
        lyricsVisible = lyricsVisible,
        lyrics = { Box(Modifier.fillMaxSize().testTag("lyrics")) }
    )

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
    private fun Cover(modifier: Modifier, preferredSize: Dp) {
        BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
            Box(Modifier.size(minOf(maxWidth, maxHeight, preferredSize)).testTag("cover"))
        }
    }

    @Composable
    private fun Slot(tag: String, height: Dp) {
        Box(Modifier.fillMaxWidth().height(height).testTag(tag))
    }

    @Composable
    private fun GridRow(tag: String, sizes: List<Dp>) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = NowPlayingTabletopGrid) {
            sizes.forEachIndexed { index, size -> Box(Modifier.size(size).testTag("$tag$index")) }
        }
    }
}
