package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import moe.ouom.neriplayer.ui.playback.gesture.CoverDeck

/** 横屏时封面滑到边上，在这么宽的一段里隐去 */
private val SIDE_FADE_WIDTH = 56.dp

/** 封面离开中间多远时两侧淡到底，单位是张 */
private const val SIDE_FADE_FULL = 0.06f

/** 封面在正中间时边上不淡，离开一点点就淡到底，这样开始和停下时都不会突然变样 */
internal fun coverSideFade(scroll: Float): Float = (abs(scroll - scroll.roundToInt()) / SIDE_FADE_FULL).coerceAtMost(1f)

/** 封面上下不裁，不然投影会缺一截 */
internal fun Modifier.clipSides(room: Dp): Modifier = drawWithContent {
    val margin = room.toPx()
    clipRect(-margin, -size.height, size.width + margin, size.height * 2f) { this@drawWithContent.drawContent() }
}

/**
 * 封面滑向两侧时慢慢隐去，不会被齐齐切掉一块。停着时什么也不多画
 *
 * 要淡的只有两条边，所以只把这两条先画到另一张画布上，中间那一大块照常直接画。渐变也只在大小变了时重新做
 */
internal fun Modifier.fadeSides(room: Dp, deck: CoverDeck): Modifier = drawWithCache {
    val margin = room.toPx()
    val area = Rect(-margin, -size.height, size.width + margin, size.height * 2f)
    val fade = SIDE_FADE_WIDTH.toPx().coerceAtMost(area.width / 2f)
    // 取整像素，两块接起来的地方既不会重叠也不会漏一条缝
    val inner = area.copy(left = (area.left + fade).roundToInt().toFloat(), right = (area.right - fade).roundToInt().toFloat())
    val edges = listOf(
        FadingEdge(area.copy(right = inner.left), Brush.horizontalGradient(Gone, area.left, area.left + fade)),
        FadingEdge(area.copy(left = inner.right), Brush.horizontalGradient(Gone, area.right, area.right - fade))
    )
    onDrawWithContent {
        val strength = coverSideFade(deck.scroll)
        if (strength == 0f) {
            clipRect(area.left, area.top, area.right, area.bottom) { this@onDrawWithContent.drawContent() }
        } else {
            clipRect(inner.left, inner.top, inner.right, inner.bottom) { this@onDrawWithContent.drawContent() }
            edges.forEach { it.draw(this, strength) }
        }
    }
}

/** 从最外面到里面，擦掉的越来越少 */
private val Gone = listOf(Color.Black, Color.Transparent)

/** 一条要隐去的边 */
private class FadingEdge(private val area: Rect, private val mask: Brush) {
    private val layer = Paint()

    fun draw(scope: ContentDrawScope, strength: Float) = with(scope) {
        clipRect(area.left, area.top, area.right, area.bottom) {
            val canvas = drawContext.canvas
            canvas.saveLayer(area, layer)
            scope.drawContent()
            drawRect(mask, area.topLeft, area.size, alpha = strength, blendMode = BlendMode.DstOut)
            canvas.restore()
        }
    }
}
