package moe.ouom.neriplayer.ui.component.lyrics.card

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import kotlin.math.roundToInt
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardFont
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardStyle
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardTheme

/** 全部版式都按 1080 宽的坐标来排，输出多大只是整体缩放。 */
internal const val CardWidth = 1080f

/** 自适应高度的上限，再长就缩小文字，避免生成打不开的大图。 */
internal const val MaxCardHeight = CardWidth * 8f
private const val SansWeight = 600

internal data class LyricCardContent(val title: String, val artist: String, val lines: List<LyricCardLine>)

/** 一次绘制的全部输入。 */
internal class LyricCardInput(
    val content: LyricCardContent,
    val style: LyricCardStyle,
    val assets: LyricCardAssets
) {
    val customColor: Int? = parseCardColor(style.colorHex)
    val accent: Int = customColor ?: assets.seed
    val typeface: Typeface = when (style.effectiveFont) {
        LyricCardFont.SANS -> Typeface.create(Typeface.SANS_SERIF, SansWeight, false)
        LyricCardFont.SERIF -> Typeface.SERIF
    }
    val lines: List<LyricCardLine> =
        if (style.showTranslation) content.lines else content.lines.map { it.copy(translation = null) }
}

/**
 * 歌词在版式里的位置。[top] 之上和 [below] 之下留给封面、歌名等；空间有富余时
 * [gravity] 决定歌词靠上（0）、居中（0.5）还是靠下（1）。[art] 是图片占的位置。
 */
internal class LyricCardPlan(
    val top: Float,
    val below: Float,
    val left: Float,
    val textSize: Float,
    val ink: Int,
    val width: Float = CardWidth - left * 2f,
    val minHeight: Float = 0f,
    val gravity: Float = 0.5f,
    val art: RectF? = null
)

internal interface LyricCardPainter {
    /** [fixedHeight] 为空表示高度跟着歌词走；[artScale] 小于 1 时图片让出位置给歌词。 */
    fun plan(input: LyricCardInput, fixedHeight: Float?, artScale: Float): LyricCardPlan

    /** 画歌词以外的一切。 */
    fun draw(canvas: Canvas, input: LyricCardInput, height: Float, plan: LyricCardPlan)
}

/** 画好的图片。[grown] 表示选的比例放不下，图片加长了；[cut] 表示加长到上限也没放全，末尾是省略号。 */
internal class RenderedLyricCard(val bitmap: Bitmap, val grown: Boolean, val cut: Boolean)

/** 固定比例放不下时，先把图片一档档缩小，再缩小文字，最后才把图片加长；歌词不会因为比例被截断。 */
private val ArtScales = listOf(1f, 0.8f, 0.6f, 0.42f)
private const val ComfortableTextScale = 0.78f

private class Arrangement(val plan: LyricCardPlan, val block: LyricBlock, val fixedHeight: Float?) {
    val comfortable: Boolean get() = !block.cut && block.textScale >= ComfortableTextScale
}

private fun arrange(input: LyricCardInput, painter: LyricCardPainter, ratioHeight: Float?): Arrangement {
    fun attempt(fixedHeight: Float?, artScale: Float = 1f): Arrangement {
        val plan = painter.plan(input, fixedHeight, artScale)
        val style = input.style
        val text = LyricTextStyle(input.typeface, plan.textSize * style.textPercent / 100f, plan.ink, style.effectiveAlign)
        val room = (fixedHeight ?: MaxCardHeight) - plan.top - plan.below
        return Arrangement(plan, layoutLyricBlock(input.lines, text, plan.width, room), fixedHeight)
    }
    if (ratioHeight == null) return attempt(null)
    val full = attempt(ratioHeight)
    val scales = if (full.plan.art == null) emptyList() else ArtScales
    val fitted = scales.asSequence().map { attempt(ratioHeight, it) }.firstOrNull { it.comfortable }
        ?: scales.lastOrNull()?.let { attempt(ratioHeight, it) }
        ?: full
    return if (fitted.block.cut) attempt(null) else fitted
}

internal fun renderLyricCard(
    content: LyricCardContent,
    style: LyricCardStyle,
    assets: LyricCardAssets,
    widthPx: Int
): RenderedLyricCard {
    val input = LyricCardInput(content, style, assets)
    val painter = lyricCardPainter(style.theme)
    val ratioHeight = style.ratio.heightPerWidth?.times(CardWidth)
    val arrangement = arrange(input, painter, ratioHeight)
    val plan = arrangement.plan
    val block = arrangement.block
    val height = arrangement.fixedHeight ?: maxOf(plan.minHeight, plan.top + block.height + plan.below)
    val spare = (height - plan.top - plan.below - block.height).coerceAtLeast(0f)
    val top = plan.top + spare * plan.gravity

    val scale = widthPx / CardWidth
    val bitmap = createBitmap(widthPx, (height * scale).roundToInt())
    val canvas = Canvas(bitmap)
    canvas.scale(scale, scale)
    painter.draw(canvas, input, height, plan)
    canvas.withTranslation(plan.left, top) { block.draw(this) }
    return RenderedLyricCard(bitmap, grown = ratioHeight != null && arrangement.fixedHeight == null, cut = block.cut)
}

private fun lyricCardPainter(theme: LyricCardTheme): LyricCardPainter = when (theme) {
    LyricCardTheme.COVER -> CoverCardPainter
    LyricCardTheme.POSTER -> PosterCardPainter
    LyricCardTheme.INSTANT -> InstantCardPainter
    LyricCardTheme.VINYL -> VinylCardPainter
    LyricCardTheme.LETTER -> LetterCardPainter
    LyricCardTheme.SOLID -> SolidCardPainter
    LyricCardTheme.TICKET -> TicketCardPainter
}
