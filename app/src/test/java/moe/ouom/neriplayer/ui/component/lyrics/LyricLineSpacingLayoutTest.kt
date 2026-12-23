package moe.ouom.neriplayer.ui.component.lyrics

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w400dp-h800dp-440dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LyricLineSpacingLayoutTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var spacingScale by mutableStateOf(1f)

    private fun rawLrc(lyrics: List<LyricEntry>) =
        lyrics.joinToString("\n") { "[00:%02d.00]%s".format(it.startTimeMs / 1_000L, it.text) }

    private fun renderFullScreen(lyrics: List<LyricEntry>, translations: List<LyricEntry> = emptyList()) {
        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLyricLineSpacingScale provides spacingScale) {
                    Box(Modifier.size(320.dp, 640.dp)) {
                        AdvancedLyricsView(
                            lyrics = lyrics,
                            currentTimeMs = 20_500L,
                            rawLyrics = rawLrc(lyrics),
                            rawTranslatedLyrics = rawLrc(translations).ifEmpty { null },
                            translatedLyrics = translations,
                            textColor = Color.White,
                            lyricFontScale = 1f,
                            modifier = Modifier.fillMaxSize(),
                            onSeekTo = {}
                        )
                    }
                }
            }
        }
    }

    private fun awaitText(text: String) = composeRule.waitUntil(10_000L) {
        composeRule.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun bounds(text: String) =
        composeRule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    @Test
    fun `the sung line stays where it was when the spacing changes`() {
        renderFullScreen(List(40) { LyricEntry("Line $it", it * 1_000L, (it + 1) * 1_000L) })
        awaitText("Line 20")
        composeRule.waitForIdle()
        val sungTop = bounds("Line 20").top
        val distance = bounds("Line 21").top - sungTop

        for (scale in listOf(2f, 0.5f)) {
            composeRule.runOnIdle { spacingScale = scale }
            composeRule.mainClock.advanceTimeBy(2_000L)
            composeRule.waitForIdle()
            val movedDistance = bounds("Line 21").top - bounds("Line 20").top
            assertTrue("$scale: $movedDistance vs $distance", if (scale > 1f) movedDistance > distance else movedDistance < distance)
            // 行首的空白也随行距变化，所以容许几个 dp 的出入
            assertEquals("scale $scale", sungTop, bounds("Line 20").top, 12f * composeRule.density.density)
        }
    }

    @Test
    fun `the rows of a wrapped line follow the spacing in full screen lyrics`() {
        renderFullScreen(wrappingLyrics)
        assertWrappedRowsFollowTheSpacing()
    }

    @Test
    fun `only wrapped rows change height on the cover page`() {
        val lyrics = listOf(
            LyricEntry("Line 0", 0L, 1_000L, translation = "短句"),
            LyricEntry(LONG_LINE, 1_000L, 30_000L),
            LyricEntry("一句歌词", 30_000L, 31_000L)
        )
        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLyricLineSpacingScale provides spacingScale) {
                    SyncedLyricsView(
                        lyrics = lyrics,
                        currentTimeMs = 250L,
                        modifier = Modifier.size(320.dp, 640.dp),
                        lyricBlurEnabled = false,
                        visualEffectsEnabled = false,
                        stableEmbeddedViewport = true
                    )
                }
            }
        }
        assertWrappedRowsFollowTheSpacing()
        for (text in listOf("一句歌词", "短句")) assertRowHeightIsConstant(text)
    }

    @Test
    fun `one of the last lines moves to its place again on the cover page`() {
        var restarts by mutableIntStateOf(0)
        composeRule.setContent {
            CompositionLocalProvider(LocalLyricLineSpacingScale provides spacingScale) {
                key(restarts) {
                    SyncedLyricsView(
                        lyrics = List(40) { LyricEntry("Line $it", it * 1_000L, (it + 1) * 1_000L) },
                        currentTimeMs = 38_500L,
                        modifier = Modifier.size(320.dp, 640.dp),
                        lyricBlurEnabled = false,
                        visualEffectsEnabled = false
                    )
                }
            }
        }
        for (scale in listOf(0.5f, 2f, 1f)) {
            composeRule.runOnIdle { spacingScale = scale }
            composeRule.mainClock.advanceTimeBy(2_000L)
            composeRule.waitForIdle()
            val afterTheChange = top("Line 38")
            // 重新打开页面时的位置就是应有的位置
            composeRule.runOnIdle { restarts++ }
            composeRule.mainClock.advanceTimeBy(2_000L)
            composeRule.waitForIdle()
            assertEquals("scale $scale", top("Line 38"), afterTheChange, 1f)
        }
    }

    @Test
    fun `wide spacing does not push the sung line out of a short pane`() {
        composeRule.setContent {
            CompositionLocalProvider(LocalLyricLineSpacingScale provides spacingScale) {
                SyncedLyricsView(
                    lyrics = List(9) { LyricEntry("Line $it", it * 1_000L, (it + 1) * 1_000L) },
                    currentTimeMs = 4_500L,
                    modifier = Modifier.size(320.dp, 40.dp),
                    fontSize = 18.sp,
                    centerPadding = 24.dp,
                    lyricBlurEnabled = false,
                    visualEffectsEnabled = false
                )
            }
        }
        val paneHeight = 40f * composeRule.density.density
        for (scale in listOf(1f, 1.5f, 2f)) {
            composeRule.runOnIdle { spacingScale = scale }
            composeRule.mainClock.advanceTimeBy(2_000L)
            composeRule.waitForIdle()
            val bottom = top("Line 4") + node("Line 4").size.height
            assertTrue("scale $scale: $bottom of $paneHeight", bottom <= paneHeight + 1f)
        }
    }

    // 不受父布局裁剪的位置
    private fun top(text: String) = node(text).positionInRoot.y

    private fun node(text: String) =
        composeRule.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().first()

    @Test
    fun `only wrapped translations change height in full screen lyrics`() {
        renderFullScreen(
            listOf(LyricEntry("Line 0", 0L, 1_000L), LyricEntry("Line 1", 1_000L, 30_000L)),
            listOf(LyricEntry("Short", 0L, 1_000L), LyricEntry(LONG_LINE, 1_000L, 30_000L))
        )
        assertWrappedRowsFollowTheSpacing()
        for (text in listOf("Line 1", "Short")) assertRowHeightIsConstant(text)
    }

    private fun assertRowHeightIsConstant(text: String) {
        val heights = heightsAtEverySpacing(text)
        assertEquals("$text $heights", 1, heights.distinct().size)
    }

    private fun assertWrappedRowsFollowTheSpacing() {
        val heights = heightsAtEverySpacing(LONG_LINE)
        assertTrue("$heights", heights[0] < heights[1] && heights[1] < heights[2])
    }

    // 取布局高度，不受当前行缩放动画影响
    private fun heightsAtEverySpacing(text: String): List<Int> {
        awaitText(text)
        return listOf(0.5f, 1f, 2f).map { scale ->
            composeRule.runOnIdle { spacingScale = scale }
            composeRule.waitForIdle()
            composeRule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().size.height
        }
    }

    private companion object {
        const val LONG_LINE = "A sentence that is far too long for one row and has to wrap onto the next ones"
        val wrappingLyrics = listOf(LyricEntry("Line 0", 0L, 1_000L), LyricEntry(LONG_LINE, 1_000L, 30_000L))
    }
}
