package moe.ouom.neriplayer.ui.component.lyrics

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeAlignment
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeSyllable
import com.mocharealm.accompanist.lyrics.ui.composable.lyrics.KaraokeLineText
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KaraokeLineDrawingTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val time = mutableIntStateOf(0)
    private val unsungAlpha = mutableFloatStateOf(0.2f)

    private val syllables = listOf(
        KaraokeSyllable("昨日", 10_000, 10_400),
        KaraokeSyllable("の、", 10_400, 10_900),
        KaraokeSyllable("僕", 10_900, 11_200)
    )

    private fun showLine(words: List<KaraokeSyllable> = syllables, now: () -> Int = time::intValue) = composeRule.setContent {
        MaterialTheme {
            Box(Modifier.size(320.dp, 120.dp).background(Color.Black)) {
                KaraokeLineText(
                    line = KaraokeLine.MainKaraokeLine(words, null, KaraokeAlignment.Start, words.first().start, words.last().end),
                    currentTimeProvider = now,
                    normalLineTextStyle = TextStyle(fontSize = 28.sp),
                    unsungAlpha = unsungAlpha::floatValue
                )
            }
        }
    }

    private fun picture(): Bitmap {
        composeRule.waitForIdle()
        return composeRule.runOnUiThread {
            val page = composeRule.activity.window.decorView
            Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888).also { page.draw(Canvas(it)) }
        }
    }

    private fun picture(ms: Int): Bitmap {
        time.intValue = ms
        return picture()
    }

    private fun View.asksToBeDrawn(): Boolean =
        isDirty || (this as? ViewGroup)?.let { group -> (0 until group.childCount).any { group.getChildAt(it).asksToBeDrawn() } } == true

    /** 从 [times] 的第一个时刻起，后面有几个时刻要求重画 */
    private fun drawnAgainFor(times: List<Int>): Int {
        picture(times.first())
        return times.drop(1).count { ms ->
            time.intValue = ms
            composeRule.waitForIdle()
            composeRule.runOnUiThread { composeRule.activity.window.decorView.asksToBeDrawn() }.also { picture() }
        }
    }

    @Test
    fun `a line is drawn again only while it is being sung`() {
        showLine()

        assertEquals("waiting for its turn", 0, drawnAgainFor(List(20) { it * 400 }))
        assertEquals("already over", 0, drawnAgainFor(List(20) { 12_000 + it * 400 }))
        assertEquals("being sung", 19, drawnAgainFor(List(20) { 10_000 + it * 50 }))
    }

    @Test
    fun `the last word still finishes rising after the line has ended`() {
        showLine()

        assertFalse(picture(11_250).sameAs(picture(11_599)))
        assertTrue(picture(11_601).sameAs(picture(60_000)))
        assertTrue(picture(0).sameAs(picture(9_999)))
    }

    @Test
    fun `a line without a known end moves as well`() {
        showLine(listOf(KaraokeSyllable("昨日", 10_000, Int.MAX_VALUE)))

        assertFalse(picture(10_000).sameAs(picture(10_699)))
        assertEquals(4, drawnAgainFor(List(5) { 10_000 + it * 100 }))
    }

    /** 上面 [bottom] 行、最左边 [x] 列里有多少个看得见的亮点，光晕最外圈淡到看不出的不算 */
    private fun Bitmap.inkLeftOf(x: Int, bottom: Int): Int =
        (0 until bottom).sumOf { y -> (0 until x).count { AndroidColor.green(getPixel(it, y)) > 32 } }

    /** “dear運命は” 中间没有空格，长音放大时不能把整句当成一个词往两边推 */
    @Test
    @Config(qualifiers = "w800dp-h400dp-land-mdpi")
    fun `a held word next to Japanese stays inside the line`() {
        val held = listOf("dear", "運", "命", "は", "不", "条", "理", "だ", "と", "知", "っ", "て", "い", "る").mapIndexed { index, text ->
            KaraokeSyllable(text, 10_000 + index * 1_200, 11_200 + index * 1_200)
        }
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.size(640.dp, 160.dp).background(Color.Black)) {
                    KaraokeLineText(
                        line = KaraokeLine.MainKaraokeLine(held, null, KaraokeAlignment.Start, held.first().start, held.last().end),
                        currentTimeProvider = time::intValue,
                        normalLineTextStyle = TextStyle(fontSize = 32.sp),
                        unsungAlpha = unsungAlpha::floatValue
                    )
                }
            }
        }

        // 行首在 16dp 处，左边留给光晕和轻微放大的只有几个像素
        val pictures = (held.first().start..held.last().end step 200).associateWith(::picture)
        val ink = pictures.mapValues { it.value.inkLeftOf(4, 160) }
        assertEquals("$ink", 0, ink.values.max())
        assertTrue("the line itself is drawn", pictures.values.all { it.inkLeftOf(200, 160) > 100 })
    }

    /** 时间不一定是 Compose 认得的状态。别的原因要重画时，画的得是现在，不是第一次记下的时间 */
    @Test
    fun `a new picture uses the time of now`() {
        var clock = 0
        showLine { clock }
        val waiting = picture()

        clock = 60_000
        unsungAlpha.floatValue = 0.3f
        picture()
        unsungAlpha.floatValue = 0.2f

        assertFalse("still shows the time of the first picture", picture().sameAs(waiting))
    }

    private fun asksForFramesWhilePlaying(lyrics: List<LyricEntry>): Boolean {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MaterialTheme {
                AdvancedLyricsView(
                    lyrics = lyrics,
                    currentTimeMs = 5_000L,
                    textColor = Color.White,
                    lyricFontScale = 1f,
                    isPlaying = true,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        // 歌词在后台准备好才显示，显示后再走两秒，等入场和滚动的动画结束
        composeRule.waitUntil(10_000L) {
            composeRule.mainClock.advanceTimeBy(50L)
            composeRule.onAllNodesWithText("Line", substring = true, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.mainClock.advanceTimeBy(2_000L)
        return Recomposer.runningRecomposers.value.any { it.hasPendingWork }
    }

    @Test
    fun `plain lyrics leave the screen alone between two lines`() {
        assertFalse(asksForFramesWhilePlaying(List(4) { LyricEntry("Line $it", it * 4_000L, (it + 1) * 4_000L) }))
    }

    @Test
    fun `sung words and the plain lines next to them get every frame`() {
        val sung = LyricEntry("sung", 16_000L, 17_000L, listOf(WordTiming(16_000L, 17_000L, 4)))
        val plain = List(4) { LyricEntry("Line $it", it * 4_000L, (it + 1) * 4_000L) }
        assertTrue(asksForFramesWhilePlaying(plain + sung))
    }
}
