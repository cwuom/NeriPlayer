package moe.ouom.neriplayer.ui.component.song

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.materialkolor.hct.Hct
import kotlin.math.abs
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.LocalNeriTargetColorScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "w400dp-h600dp-mdpi")
class PlayingRowHighlightTest {
    @get:Rule
    val rule = createComposeRule()

    private var playing by mutableIntStateOf(0)
    private var accent by mutableStateOf(Color.Red)
    private val filled = playingRowColors(Color.Red, Color.White).container

    private fun show(content: @Composable () -> Unit) = rule.setContent {
        CompositionLocalProvider(LocalNeriTargetColorScheme provides lightColorScheme(background = Color.White)) {
            Box(Modifier.background(Color.White)) { content() }
        }
    }

    @Composable
    private fun Row(index: Int) =
        Box(
            Modifier.fillMaxWidth().height(ROW).testTag("row $index")
                .playingRowHighlight(index == playing, accent)
        )

    private fun row(index: Int) = rule.onNodeWithTag("row $index").captureToImage().toPixelMap()

    /** 行中间的底色，避开了圆角 */
    private fun middle(index: Int): Color = row(index).let { it[it.width / 2, it.height / 2] }

    private fun assertColor(expected: Color, actual: Color) = assertTrue(
        "expected $expected but was $actual",
        abs(expected.red - actual.red) < TOLERANCE && abs(expected.green - actual.green) < TOLERANCE &&
            abs(expected.blue - actual.blue) < TOLERANCE
    )

    @Test
    fun onlyThePlayingRowIsFilled() {
        show { Column { repeat(2) { Row(it) } } }

        val playingRow = row(0)
        val center = playingRow.height / 2
        assertColor(filled, middle(0))
        assertColor("the margin stays empty", Color.White, playingRow[3, center])
        assertColor("no outline around the fill", filled, playingRow[8, center])
        assertColor("round corners", Color.White, playingRow[9, 3])
        assertColor(Color.White, middle(1))
    }

    @Test
    fun theNextSongFadesInWhileTheLastOneFadesOut() {
        show { Column { repeat(2) { Row(it) } } }
        assertColor(filled, middle(0))

        rule.mainClock.autoAdvance = false
        playing = 1
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeBy(PLAYING_ROW_FADE_MILLIS / 2L)
        listOf(middle(0), middle(1)).forEach { halfway ->
            assertTrue("$halfway is on the way", halfway.green > filled.green + TOLERANCE && halfway.green < 1f - TOLERANCE)
        }

        rule.mainClock.advanceTimeBy(PLAYING_ROW_FADE_MILLIS.toLong())
        assertColor(Color.White, middle(0))
        assertColor(filled, middle(1))
    }

    @Test
    fun aRowReusedForAnotherSongShowsNoTraceOfTheHighlight() {
        val list = LazyListState()
        show { LazyColumn(Modifier.height(ROW * 4).fillMaxWidth(), list) { items(60) { Row(it) } } }
        assertColor(filled, middle(0))

        rule.mainClock.autoAdvance = false
        for (first in listOf(4, 8, 12, 30)) {
            rule.runOnUiThread { list.requestScrollToItem(first) }
            rule.mainClock.advanceTimeByFrame()
            repeat(4) { assertColor("row ${first + it}", Color.White, middle(first + it)) }
        }
        rule.runOnUiThread { list.requestScrollToItem(0) }
        rule.mainClock.advanceTimeByFrame()
        assertColor("the playing row is complete as soon as it is back", filled, middle(0))
    }

    @Test
    fun aRowReusedHalfWayThroughTheFadeStartsClean() {
        val list = LazyListState()
        show { LazyColumn(Modifier.height(ROW * 4).fillMaxWidth(), list) { items(60) { Row(it) } } }
        assertColor(filled, middle(0))

        rule.mainClock.autoAdvance = false
        playing = 59
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeBy(PLAYING_ROW_FADE_MILLIS / 2L)
        assertTrue("the fade is half way", middle(0).green < 1f - TOLERANCE)

        for (first in listOf(10, 20, 30)) {
            rule.runOnUiThread { list.requestScrollToItem(first) }
            repeat(3) {
                rule.mainClock.advanceTimeByFrame()
                repeat(4) { assertColor("row ${first + it}", Color.White, middle(first + it)) }
            }
        }
    }

    /** 修饰符前后相等，Compose 就不会去更新和重画那一行 */
    @Test
    fun aNewAccentTouchesOnlyThePlayingRow() {
        val modifiers = arrayOfNulls<Modifier>(2)
        show {
            Column { repeat(2) { Row(it) } }
            repeat(2) { modifiers[it] = Modifier.playingRowHighlight(it == playing, accent) }
        }
        rule.waitForIdle()
        val (current, plain) = modifiers.toList()

        accent = Color.Blue
        rule.waitForIdle()
        assertEquals("the other rows keep what they had", plain, modifiers[1])
        assertNotEquals("the playing row changes", current, modifiers[0])
        assertTrue("the playing row takes the new color", middle(0).let { it.blue > it.red })
    }

    @Test
    fun theTitleKeepsTheTextColorOnAWallpaper() {
        var wallpaper by mutableStateOf(false)
        var title = Color.Unspecified
        val blue = Color(0xFF1A4FA0)
        show { CompositionLocalProvider(LocalHasCustomBackground provides wallpaper) { title = playingRowTitleColor(blue, Color.Black) } }
        rule.runOnIdle { assertEquals(playingRowColors(blue, Color.White).accent, title) }

        wallpaper = true
        rule.runOnIdle { assertEquals(Color.Black, title) }
    }

    @Test
    fun aRowSmallerThanItsMarginsDrawsNothing() {
        show { Box(Modifier.size(12.dp, 3.dp).testTag("row 0").playingRowHighlight(true, Color.Red)) }
        assertColor(Color.White, middle(0))
    }

    @Test
    fun theWallpaperShowsThroughTheFill() {
        show { CompositionLocalProvider(LocalHasCustomBackground provides true) { Row(0) } }
        assertEquals(WALLPAPER_CONTAINER_ALPHA, 1f - (middle(0).green - filled.green) / (1f - filled.green), 0.06f)
    }

    @Test
    fun everyAccentIsReadableAndTheRowStandsOut() {
        val pages = listOf(Color.White, Color(0xFFF2F1F6), Color(0xFFFEF7FF), Color.Black, Color(0xFF0F0F10), Color(0xFF141218))
        val accents = (0 until 360 step 10).flatMap { hue -> listOf(0.38f, 0.66f).map { Color.hsl(hue.toFloat(), 0.6f, it) } }
        for (page in pages) for (accent in accents + listOf(Color.Gray, Color.Black, Color.White)) {
            val colors = playingRowColors(accent, page)
            val label = colors.accent.copy(alpha = 0.12f).compositeOver(colors.container)
            for (behind in listOf(colors.container, label)) {
                val contrast = ColorUtils.calculateContrast(colors.accent.toArgb(), behind.toArgb())
                assertTrue("$accent on $page has contrast $contrast", contrast >= 4.5)
            }
            val difference = abs(tone(colors.container) - tone(page))
            assertTrue("$accent on $page differs by $difference", difference in 3.0..15.0)
        }
    }

    /** 蓝灰是没取到封面颜色时的默认色，换成黄色封面要平滑过去，中途不能绿一下再跳成琥珀色 */
    @Test
    fun theColorMovesSmoothlyToAYellowCover() {
        accent = Color(0xFF3E5B84)
        show { Row(0) }
        val start = middle(0)

        rule.mainClock.autoAdvance = false
        accent = Color(0xFF9B9B27)
        Snapshot.sendApplyNotifications()
        val frames = listOf(start) + List(PLAYING_ROW_FADE_MILLIS / 16 + 4) { rule.mainClock.advanceTimeByFrame(); middle(0) }
        assertColor(playingRowColors(accent, Color.White).container, frames.last())
        frames.zipWithNext { last, next ->
            val step = maxOf(abs(last.red - next.red), abs(last.green - next.green), abs(last.blue - next.blue))
            assertTrue("$last jumped to $next", step < 0.04f)
        }
        assertTrue("$frames never turns green", frames.none { it.green > it.red + TOLERANCE && it.green > it.blue + TOLERANCE })
    }

    @Test
    fun yellowDoesNotTurnOlive() {
        for (hue in 40..80) {
            val title = playingRowColors(Color.hsl(hue.toFloat(), 0.6f, 0.38f), Color.White).accent
            val actual = Hct.fromInt(title.toArgb()).hue
            assertTrue("hue $hue became $actual", actual <= 80.0 || actual >= 140.0)
        }
    }

    private fun tone(color: Color) = Hct.fromInt(color.toArgb()).tone

    private fun assertColor(message: String, expected: Color, actual: Color) =
        runCatching { assertColor(expected, actual) }.getOrElse { throw AssertionError("$message: ${it.message}") }

    private companion object {
        val ROW = 60.dp
        const val TOLERANCE = 0.02f
    }
}
