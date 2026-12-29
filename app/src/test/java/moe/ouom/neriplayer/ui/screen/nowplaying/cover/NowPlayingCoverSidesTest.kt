package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as Argb
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import moe.ouom.neriplayer.mod.manifest.ModCoverMotion
import moe.ouom.neriplayer.mod.ui.CoverMotion
import moe.ouom.neriplayer.ui.playback.gesture.CoverDeck
import moe.ouom.neriplayer.ui.playback.gesture.CoverSteps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 只把两条边画到另一张画布上，看起来要和整块都画过去时一样 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NowPlayingCoverSidesTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var deck: CoverDeck

    private fun show() = composeRule.setContent {
        val scope = rememberCoroutineScope()
        deck = remember {
            CoverDeck(scope).apply { adjust(CoverMotion(ModCoverMotion()), CoverSteps({ true }) { _, _ -> }, deep = false) }
        }
        Column(Modifier.background(Color.Black)) {
            Stripes("whole", Modifier.fadedAsAWhole(deck))
            Stripes("edges", Modifier.fadeSides(ROOM, deck))
        }
    }

    /** 中间那块两侧各露出 [ROOM]，像横屏时的封面 */
    @Composable
    private fun Stripes(tag: String, faded: Modifier) {
        Box(Modifier.size(180.dp + ROOM * 2, 40.dp).testTag(tag), Alignment.Center) {
            Box(faded.size(180.dp, 40.dp).drawBehind {
                val margin = ROOM.toPx()
                val width = 7.dp.toPx()
                var left = -margin
                var index = 0
                while (left < size.width + margin) {
                    drawRect(STRIPES[index++ % STRIPES.size], Offset(left, 0f), Size(width, size.height))
                    left += width
                }
            })
        }
    }

    /** 一次把整块都画到另一张画布上的做法，拿来对照 */
    private fun Modifier.fadedAsAWhole(deck: CoverDeck): Modifier = drawWithContent {
        val area = Rect(-ROOM.toPx(), -size.height, size.width + ROOM.toPx(), size.height * 2f)
        val strength = coverSideFade(deck.scroll)
        clipRect(area.left, area.top, area.right, area.bottom) {
            if (strength == 0f) return@clipRect this@drawWithContent.drawContent()
            drawContext.canvas.saveLayer(area, Paint())
            this@drawWithContent.drawContent()
            val width = 56.dp.toPx() / area.width
            val edge = Color.Black.copy(alpha = 1f - strength)
            val mask = Brush.horizontalGradient(0f to edge, width to Color.Black, 1f - width to Color.Black, 1f to edge, startX = area.left, endX = area.right)
            drawRect(mask, area.topLeft, area.size, blendMode = BlendMode.DstIn)
            drawContext.canvas.restore()
        }
    }

    private fun slideTo(scroll: Float) = composeRule.runOnIdle {
        deck.pull(-(scroll - deck.scroll) * 100f * deck.motion.span, 100f)
        assertEquals(scroll, deck.scroll, 0.001f)
    }

    private fun row(tag: String): List<Int> {
        val area = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        return composeRule.runOnUiThread {
            val view = composeRule.activity.window.decorView
            val shot = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
            val top = IntArray(2).also(view.findViewById<View>(android.R.id.content)::getLocationInWindow)[1]
            (area.left.toInt() until area.right.toInt()).map { shot.getPixel(it, top + area.center.y.toInt()) }
        }
    }

    private fun List<Int>.differsFrom(other: List<Int>): Int = zip(other).maxOf { (one, two) ->
        maxOf(abs(Argb.red(one) - Argb.red(two)), abs(Argb.green(one) - Argb.green(two)), abs(Argb.blue(one) - Argb.blue(two)))
    }

    @Test
    fun fadingOnlyTheEdgesLooksTheSame() {
        show()
        composeRule.runOnIdle { deck.grab() }
        val clear = row("edges")
        assertEquals("nothing is faded at rest", 0, clear.differsFrom(row("whole")))
        for (scroll in listOf(0.015f, 0.04f, 0.3f, 0.5f, 0.98f)) {
            slideTo(scroll)
            val edges = row("edges")
            val difference = edges.differsFrom(row("whole"))
            assertTrue("at $scroll one pixel is $difference off", difference <= 2)
            assertTrue("the outermost pixel is on its way out", edges.first() != clear.first() && edges.last() != clear.last())
            assertEquals("the middle is untouched", clear.subList(70, 190), edges.subList(70, 190))
        }
    }

    private companion object {
        val ROOM = 40.dp
        val STRIPES = listOf(Color.White, Color.Red, Color(0xFF20C060), Color(0xFF3060FF))
    }
}
