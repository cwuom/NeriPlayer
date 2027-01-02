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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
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
import org.robolectric.annotation.GraphicsMode

/** 每一行各用一根弹簧跟随滚动，换句比弹簧停下来还快时，字也不能压到别的行上 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AdvancedLyricsOverlapTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var position by mutableLongStateOf(0L)
    private var rowsBefore = emptySet<Int>()

    /** 每三句有一句要折成几行：换到它和离开它时，别的行要挪得远得多 */
    private val lyrics = List(LINES) { index ->
        val start = index * LINE_MS
        val text = if (index % 3 == 1) "A much longer line that needs several rows on a narrow screen" else "Line"
        val half = text.length / 2
        LyricEntry(
            text,
            start,
            start + LINE_MS,
            listOf(WordTiming(start, start + LINE_MS / 2, half), WordTiming(start + LINE_MS / 2, start + LINE_MS, text.length - half)),
            translation = "$TRANSLATION$index"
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
            composeRule.onAllNodesWithText(TRANSLATION, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.mainClock.advanceTimeBy(2_000L)
        composeRule.mainClock.autoAdvance = false
    }

    /**
     * 屏幕里看得见的每一行的上下边，按歌词的先后排。整页也能点，靠文字认出哪些是行；列表提前备好、还没摆出来的行不算。
     * 刚出现的行也要等下一帧：第一帧读到的是列表给它的位置，还没算上弹簧
     */
    private fun rows(): Map<Int, Pair<Float, Float>> {
        val rows = composeRule.onAllNodes(hasClickAction() and hasText(TRANSLATION, substring = true)).fetchSemanticsNodes()
            .filter { it.layoutInfo.isPlaced }
            .associateBy { node -> node.config[SemanticsProperties.Text].firstNotNullOf { it.text.substringAfter(TRANSLATION, "").toIntOrNull() } }
        val known = rows.filterKeys { it in rowsBefore }
        rowsBefore = rows.keys
        return known.toSortedMap()
            .mapValues { (_, node) -> node.drawnTop().let { it to it + node.size.height } }
            .filterValues { (top, bottom) -> bottom > 0f && top < 640f }
    }

    /**
     * 这一行画在哪里。不能用 positionInRoot：它会用 Compose 记下的位置，一行只在自己的弹簧上挪动时，记下的可能还是挪动之前的。
     * 从外到里一层层加起来的，才和画面一致
     */
    private fun SemanticsNode.drawnTop(): Float {
        val row = layoutInfo.coordinates
        val page = generateSequence(row) { it.parentLayoutCoordinates }.last()
        return page.localPositionOf(row, Offset.Zero).y
    }

    /** 相邻两行最多压住多少。字的上下各有 8dp 空白，两份空白都用完以后就是字压到字 */
    private fun worstOverlapWhile(times: Iterable<Long>): Float = times.maxOf { ms ->
        position = ms
        composeRule.mainClock.advanceTimeByFrame()
        rows().values.zipWithNext { (_, bottom), (nextTop, _) -> bottom - nextTop }.maxOrNull() ?: 0f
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

    /** 拖进度、点歌词会一次跳过好几句，离得远的行跟得慢，最容易压到前面 */
    @Test
    fun `jumping over several lines never covers a line`() {
        show(startMs = 0L)
        for (line in listOf(5, 10, 6, 14, 20, 12, 3)) {
            val overlap = worstOverlapWhile(List(JUMP_FRAMES) { line * LINE_MS + 8L })
            assertTrue("rows overlap by $overlap", overlap <= EMPTY_EDGES)
            val shown = rows().keys
            assertTrue("line $line and its neighbours are on the screen, not $shown", shown.containsAll(listOf(line - 1, line, line + 1)))
        }
    }

    @Test
    fun `the rows come to rest next to each other`() {
        show(startMs = 0L)
        worstOverlapWhile(0L..12 * LINE_MS step 16L)
        composeRule.mainClock.advanceTimeBy(4_000L)
        val gaps = rows().values.zipWithNext { (_, bottom), (nextTop, _) -> nextTop - bottom }
        assertTrue("$gaps", gaps.size > 3)
        gaps.forEach { assertEquals("$gaps", 0f, it, FOCUS_GROWTH) }
    }

    private companion object {
        const val TRANSLATION = "translated "
        const val LINES = 30
        const val LINE_MS = 160L
        const val JUMP_FRAMES = 60
        const val FOCUS_GROWTH = 5f
        const val EMPTY_EDGES = 16f
    }
}
