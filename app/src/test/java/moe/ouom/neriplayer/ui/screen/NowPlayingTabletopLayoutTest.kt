package moe.ouom.neriplayer.ui.screen

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTabletopControlSizes
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTabletopFold
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTabletopGrid
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTabletopLayout
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTabletopPlayer
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingTabletopFold
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingTabletopMetrics
import moe.ouom.neriplayer.ui.screen.nowplaying.resolvePlaybackActionToolbarLayout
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
        assertTrue(shouldShowNowPlayingTabletopLyrics(true, false, hasLyrics = true))
        assertTrue(shouldShowNowPlayingTabletopLyrics(false, true, hasLyrics = true))
        assertFalse(shouldShowNowPlayingTabletopLyrics(false, false, hasLyrics = true))
        assertFalse(shouldShowNowPlayingTabletopLyrics(true, true, hasLyrics = false))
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
    fun sixToolbarKeysStayComfortableInEveryColumnWidth() {
        val fold = NowPlayingTabletopFold(384.dp, 384.dp)

        listOf(360.dp, 412.dp, 590.dp, 661.dp, 900.dp).forEach { width ->
            val metrics = metrics(DpSize(width, 793.dp), fold)
            val toolbar = resolvePlaybackActionToolbarLayout(metrics.columnWidth, 0.dp, 22.dp, 48.dp, itemCount = 6)

            assertTrue(
                "$width 宽的窗口里工具栏按键太窄: $toolbar", toolbar.minimumInteractiveComponentSize >= 45.dp
            )
            assertEquals(22.dp, toolbar.iconSize)
        }
    }

    @Test
    fun coverTitleAndControlsFormOneGroupBesideFullHeightLyrics() {
        renderTabletop(661.dp, 793.dp, NowPlayingTabletopFold(384.dp, 400.dp))

        assertGroupAroundHinge(384f, 400f)
        val cover = bounds("cover")
        val lyrics = bounds("lyrics")
        assertTrue("封面应在返回键下面", cover.top >= bounds("backBar").bottom)
        listOf("progress", "controls", "toolbar").forEach {
            assertEquals("$it 和封面同一条左沿", cover.left, bounds(it).left, 1f)
            assertEquals("$it 和封面同一条右沿", cover.right, bounds(it).right, 1f)
        }
        assertTrue("歌词从封面上沿附近开始", lyrics.top <= cover.top + 1f)
        assertEquals("歌词通到底", frame().bottom, lyrics.bottom, 1f)
        assertTrue("歌词应比封面这一栏宽: $lyrics", lyrics.width > cover.width)
    }

    @Test
    fun shortStageMovesTheBackKeyIntoTheGutter() {
        renderTabletop(809.dp, 661.dp, NowPlayingTabletopFold(318.dp, 318.dp))

        assertGroupAroundHinge(318f, 318f)
        val cover = bounds("cover")
        assertTrue("封面应和返回键同一行: $cover", cover.top < bounds("backBar").bottom)
        assertTrue("封面应用满上半屏: $cover", cover.height > 280f)
        assertEquals("返回键占一列, 封面让开", frame().left + 56f, cover.left, 1f)
        assertEquals("另一侧留出同样的宽度", frame().right - 56f, bounds("lyrics").right, 1f)
    }

    @Test
    fun groupIsCenteredWithoutLyrics() {
        renderTabletop(809.dp, 661.dp, NowPlayingTabletopFold(318.dp, 318.dp), withLyrics = false)

        assertGroupAroundHinge(318f, 318f)
        composeRule.onNodeWithTag("nowPlayingLyricPane").assertDoesNotExist()
        assertEquals(frame().center.x, bounds("cover").center.x, 1f)
        assertEquals(frame().center.x, bounds("progress").center.x, 1f)
        assertEquals("进度条和封面同宽", bounds("cover").width, bounds("progress").width, 1f)
    }

    @Test
    fun immersiveModeKeepsLyricsAndEnlargesTheCoverInLandscape() {
        val page = DpSize(809.dp, 661.dp)
        val fold = NowPlayingTabletopFold(318.dp, 318.dp)
        val standard = metrics(page, fold)
        renderTabletop(page.width, page.height, fold, immersive = true)

        val cover = bounds("cover")
        val lyrics = bounds("lyrics")
        assertTrue("封面应明显变大: $cover", cover.width >= standard.coverSize.value * 1.15f)
        assertTrue("歌词仍应有足够宽度: $lyrics", lyrics.width >= 260f)
        assertTrue("歌词应在封面右侧", lyrics.left > cover.right)
        assertEquals("歌词通到底", frame().bottom, lyrics.bottom, 1f)
        assertEquals("进度条和封面同宽", cover.width, bounds("progress").width, 1f)
        assertTrue("歌名紧跟封面", bounds("identity").top - cover.bottom in 0f..26f)
        assertConsoleAtMostAThird()
        assertTrue("控制区不应掉出页面", bounds("toolbar").bottom <= frame().bottom + 1f)
    }

    @Test
    fun immersiveCoverNeverRunsUnderAPhysicalHinge() {
        val page = DpSize(809.dp, 661.dp)
        val occluded = NowPlayingTabletopFold(318.dp, 334.dp)
        val immersive = metrics(page, occluded, immersive = true)

        assertEquals(metrics(page, occluded).coverSize, immersive.coverSize)
        assertTrue(immersive.contentTop + immersive.coverAreaHeight <= occluded.upperHeight)
    }

    @Test
    fun immersiveModeGivesThePortraitCoverMoreOfThePage() {
        val page = DpSize(661.dp, 793.dp)
        val fold = NowPlayingTabletopFold(384.dp, 384.dp)

        assertTrue(metrics(page, fold, immersive = true).coverSize >= metrics(page, fold).coverSize * 1.1f)
    }

    @Test
    fun immersiveModeOnNarrowWindowUsesTheFullWidthAndStaysAboveTheHinge() {
        renderTabletop(371.dp, 940.dp, NowPlayingTabletopFold(458.dp, 458.dp), immersive = true)

        assertCoverAboveTitle(458f, 458f)
        assertEquals(frame().width, bounds("cover").width, 1f)
        assertTrue("歌词应放得下至少一句", bounds("lyrics").height > 80f)
    }

    @Test
    fun narrowWindowPutsLyricsBetweenTheTitleAndTheConsole() {
        renderTabletop(371.dp, 940.dp, NowPlayingTabletopFold(458.dp, 458.dp))

        assertCoverAboveTitle(458f, 458f)
        assertConsoleAtMostAThird()
        val lyrics = bounds("lyrics")
        assertEquals(frame().center.x, bounds("cover").center.x, 1f)
        assertTrue("封面应占满窄屏宽度", bounds("cover").width > frame().width * 0.9f)
        assertTrue("歌名应让开右侧按键", bounds("identity").right <= bounds("titleActions").left + 1f)
        assertTrue(lyrics.top >= bounds("identity").bottom - 1f)
        assertTrue("歌词应放得下至少一句", lyrics.height > 80f)
        assertEquals("歌词文字和歌名同一条左沿", bounds("identity").left, lyrics.left + 16f, 1f)
        assertEquals(console().top, lyrics.bottom, 1f)
        assertEquals("控制区贴着底部", frame().bottom, console().bottom, 1f)
    }

    @Test
    fun consoleNeverGrowsPastItsShareOfAShortWindow() {
        renderTabletop(371.dp, 500.dp, NowPlayingTabletopFold(240.dp, 240.dp))

        assertConsoleAtMostAThird()
        assertTrue(console().bottom <= frame().bottom + 1f)
    }

    @Test
    fun transportAndToolbarShareColumnsAtTheRealSizes() {
        val secondary = NowPlayingTabletopControlSizes.secondaryButtonSize
        val primary = NowPlayingTabletopControlSizes.primaryButtonSize
        render(661.dp, 793.dp) {
            TabletopSlots(
                NowPlayingTabletopFold(384.dp, 384.dp),
                controls = { GridRow("transport", listOf(secondary, secondary, primary, secondary, secondary)) },
                toolbar = { GridRow("action", List(5) { 48.dp }) }
            )
        }

        repeat(5) { assertEquals(bounds("transport$it").center.x, bounds("action$it").center.x, 1f) }
        assertEquals("播放键对着封面正中", bounds("cover").center.x, bounds("transport2").center.x, 1f)
        repeat(4) {
            assertTrue("相邻按键之间应留缝", bounds("transport$it").right < bounds("transport${it + 1}").left)
        }
    }

    @Test
    fun narrowestSideLyricsWindowStillFitsAllFiveKeys() {
        val metrics = metrics(DpSize(590.dp, 793.dp), NowPlayingTabletopFold(384.dp, 384.dp))

        assertTrue(metrics.wide)
        assertTrue(metrics.columnWidth >= 270.dp)
        assertTrue("歌词不应比封面这一栏窄太多", 566.dp - 40.dp - metrics.columnWidth >= 250.dp)
    }

    @Test
    fun wideScreenNeverStretchesTheColumnPastTheCover() {
        val metrics = metrics(DpSize(1200.dp, 1400.dp), NowPlayingTabletopFold(700.dp, 700.dp))

        assertEquals(400.dp, metrics.coverSize)
        assertEquals(metrics.coverSize, metrics.columnWidth)
    }

    private fun metrics(page: DpSize, fold: NowPlayingTabletopFold, immersive: Boolean = false) =
        resolveNowPlayingTabletopMetrics(page, fold, backBarHeight = 56.dp, immersive = immersive)

    private fun centers(sizes: IntArray, direction: LayoutDirection): List<Int> =
        arrange(sizes, direction).mapIndexed { index, position -> position + sizes[index] / 2 }

    private fun arrange(sizes: IntArray, direction: LayoutDirection): IntArray = IntArray(sizes.size).also {
        with(NowPlayingTabletopGrid) { Density(1f).arrange(500, sizes, direction, it) }
    }

    private fun assertCoverAboveTitle(hingeTop: Float, hingeBottom: Float) {
        val cover = bounds("cover")
        assertEquals(cover.width, cover.height, 1f)
        assertTrue("封面应留在折痕上方: $cover", cover.width > 0f && cover.bottom <= frame().top + hingeTop + 1f)
        assertTrue("歌名应从折痕下方开始", bounds("identity").top >= frame().top + hingeBottom - 1f)
        assertTrue("歌名应在控制区之上", bounds("identity").bottom <= console().top + 1f)
    }

    /** 封面, 歌名和控制区紧挨着, 中间只隔着折痕 */
    private fun assertGroupAroundHinge(hingeTop: Float, hingeBottom: Float) {
        assertCoverAboveTitle(hingeTop, hingeBottom)
        assertConsoleAtMostAThird()
        val title = bounds("identity")
        assertTrue("歌名离封面太远", title.top - bounds("cover").bottom <= hingeBottom - hingeTop + 26f)
        assertTrue("歌名离进度条太远", bounds("progress").top - title.bottom <= 24f)
    }

    private fun assertConsoleAtMostAThird() {
        val console = console()
        assertTrue("控制区不应超过页面的 30%: $console", console.height <= frame().height * 0.3f + 1f)
    }

    private fun console(): Rect = bounds("nowPlayingTabletopConsole")

    private fun renderTabletop(
        width: Dp,
        height: Dp,
        fold: NowPlayingTabletopFold,
        withLyrics: Boolean = true,
        immersive: Boolean = false
    ) = render(width, height) { TabletopSlots(fold, withLyrics = withLyrics, immersive = immersive) }

    @Composable
    private fun TabletopSlots(
        fold: NowPlayingTabletopFold,
        controls: @Composable () -> Unit = { Slot("controls", 64.dp) },
        toolbar: @Composable () -> Unit = { Slot("toolbar", 48.dp) },
        withLyrics: Boolean = true,
        immersive: Boolean = false
    ) = NowPlayingTabletopLayout(
        fold = fold,
        immersive = immersive,
        backBarHeight = 56.dp,
        backBar = { Slot("backBar", 56.dp) },
        cover = { modifier, size -> Cover(modifier, size) },
        lyrics = if (withLyrics) ({ Box(Modifier.fillMaxSize().testTag("lyrics")) }) else null,
        player = NowPlayingTabletopPlayer(
            identity = { Slot("identity", 48.dp) },
            actions = { Box(Modifier.size(96.dp, 48.dp).testTag("titleActions")) },
            progress = { Slot("progress", 48.dp) },
            controls = controls,
            toolbar = toolbar
        )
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
