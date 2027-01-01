package moe.ouom.neriplayer.ui.component.lyrics

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 每一行各用一根弹簧跟随滚动，换句比弹簧停下来还快时，字也不能压到别的行上 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
class AdvancedLyricsOverlapTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var position by mutableLongStateOf(0L)

    private val lyrics = List(LINES) { index ->
        val start = index * LINE_MS
        LyricEntry(
            "Line",
            start,
            start + LINE_MS,
            listOf(WordTiming(start, start + LINE_MS / 2, 2), WordTiming(start + LINE_MS / 2, start + LINE_MS, 2)),
            translation = "translated $index"
        )
    }

    private fun show(startMs: Long) {
        position = startMs
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.size(320.dp, 640.dp)) {
                    AdvancedLyricsView(
                        lyrics = lyrics,
                        currentTimeMs = position,
                        textColor = Color.White,
                        lyricFontScale = 1f,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
        composeRule.waitUntil(10_000L) {
            composeRule.onAllNodesWithText("translated", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.mainClock.advanceTimeBy(2_000L)
        composeRule.mainClock.autoAdvance = false
    }

    private fun rows() = composeRule.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        .map { node -> node.positionInRoot.y.let { it to it + node.size.height } }
        .filter { (top, bottom) -> bottom > 0f && top < 640f }

    /** 相邻两行最多压住多少，字的上下各有 8dp 空白，超过两份就是字压到字 */
    private fun worstOverlapWhile(times: Iterable<Long>): Float = times.maxOf { ms ->
        position = ms
        composeRule.mainClock.advanceTimeByFrame()
        rows().zipWithNext { (_, bottom), (nextTop, _) -> bottom - nextTop }.maxOrNull() ?: 0f
    }

    @Test
    fun `lines that change quickly never cover each other`() {
        show(startMs = 0L)
        val overlap = worstOverlapWhile(0L until LINES * LINE_MS step 16L)
        assertTrue("rows overlap by $overlap", overlap <= EMPTY_EDGES)
    }

    @Test
    fun `going back line by line never covers a line`() {
        show(startMs = (LINES - 4) * LINE_MS)
        val overlap = worstOverlapWhile((LINES - 4) * LINE_MS downTo 2 * LINE_MS step 16L)
        assertTrue("rows overlap by $overlap", overlap <= EMPTY_EDGES)
    }

    @Test
    fun `the rows come to rest next to each other`() {
        show(startMs = 0L)
        worstOverlapWhile(0L..12 * LINE_MS step 16L)
        composeRule.mainClock.advanceTimeBy(4_000L)
        val gaps = rows().zipWithNext { (_, bottom), (nextTop, _) -> nextTop - bottom }
        assertTrue("$gaps", gaps.size > 3)
        gaps.forEach { assertEquals("$gaps", 0f, it, 1f) }
    }

    private companion object {
        const val LINES = 30
        const val LINE_MS = 160L
        const val EMPTY_EDGES = 16f
    }
}
