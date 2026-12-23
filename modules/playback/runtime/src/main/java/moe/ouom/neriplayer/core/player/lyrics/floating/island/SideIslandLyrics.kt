package moe.ouom.neriplayer.core.player.lyrics.floating.island

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.graphics.withClip
import androidx.core.graphics.withRotation
import androidx.core.graphics.withScale
import androidx.core.graphics.withTranslation
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sin

private const val COLUMN_PITCH_EM = 1.4f
private const val SMALL_KANA_SHIFT_X_EM = 0.08f
private const val SMALL_KANA_SHIFT_Y_EM = 0.1f
private const val RAISED_INK_INSET_EM = 0.1f
private const val CARD_LINE_SPACING = 1.08f
private const val CARD_MAX_LINES = 8
private const val WORD_FADE_EM = 0.35f
private const val LINE_FADE_EM = 0.9f
private const val SINGING_POP = 0.12f

internal data class LyricInk(
    val sung: Int,
    val unsung: Int,
    val sungCharacters: Float,
    val wordTimed: Boolean
)

internal sealed interface SideIslandLyrics {
    val text: String
    val width: Float
    val height: Float

    fun draw(canvas: Canvas, area: RectF, paint: TextPaint, ink: LyricInk)
}

internal class ColumnLyrics(private val vertical: VerticalLyrics, private val emPx: Float) : SideIslandLyrics {
    private val glyphBounds = Rect()
    private val pitch = emPx * COLUMN_PITCH_EM

    override val text: String = vertical.text
    override val width: Float = emPx + (vertical.columns.size - 1).coerceAtLeast(0) * pitch
    override val height: Float = vertical.length

    override fun draw(canvas: Canvas, area: RectF, paint: TextPaint, ink: LyricInk) {
        val firstCenter = area.centerX() + (vertical.columns.size - 1) * pitch / 2f
        vertical.columns.forEachIndexed { index, column ->
            val centerX = firstCenter - index * pitch
            val sungUntil = area.top + column.sungLength(ink.sungCharacters)
            column.pieces.forEach { piece ->
                val top = area.top + piece.offset
                paint.colorAlong(ink, top, top + piece.advance, sungUntil, fade(ink), sideways = false, centerX = centerX)
                drawPiece(canvas, piece, centerX, top, paint, ink)
            }
        }
        paint.shader = null
    }

    private fun drawPiece(
        canvas: Canvas, piece: VerticalPiece, centerX: Float, top: Float, paint: TextPaint, ink: LyricInk
    ) {
        val baselineShift = -(paint.ascent() + paint.descent()) / 2f
        val left = centerX - paint.measureText(piece.text) / 2f
        val baseline = top + piece.advance / 2f + baselineShift
        val pop = if (ink.wordTimed) singingPop(piece, ink.sungCharacters) else 1f
        when (piece.glyph) {
            VerticalGlyph.Upright -> canvas.withScale(pop, pop, centerX, top + piece.advance / 2f) {
                drawText(piece.text, left, baseline, paint)
            }
            VerticalGlyph.SmallKana -> canvas.drawText(
                piece.text, left + emPx * SMALL_KANA_SHIFT_X_EM, baseline - emPx * SMALL_KANA_SHIFT_Y_EM, paint
            )
            VerticalGlyph.Raised -> drawRaised(canvas, piece.text, centerX, top, paint)
            VerticalGlyph.Sideways -> canvas.withRotation(90f, centerX, top) {
                val sungUntil = top + piece.advance * piece.sungFraction(ink.sungCharacters)
                paint.colorAlong(ink, top, top + piece.advance, sungUntil, fade(ink), sideways = true, centerX = centerX)
                drawText(piece.text, centerX, top + baselineShift, paint)
            }
        }
    }

    /** 各字体里逗号、句号在字框中的位置不同，按墨迹对齐到字格右上角 */
    private fun drawRaised(canvas: Canvas, text: String, centerX: Float, top: Float, paint: TextPaint) {
        paint.getTextBounds(text, 0, text.length, glyphBounds)
        val inset = emPx * RAISED_INK_INSET_EM
        canvas.drawText(text, centerX + emPx / 2f - inset - glyphBounds.right, top + inset - glyphBounds.top, paint)
    }

    private fun fade(ink: LyricInk): Float = emPx * if (ink.wordTimed) WORD_FADE_EM else LINE_FADE_EM

    override fun equals(other: Any?): Boolean = other is ColumnLyrics && other.vertical == vertical

    override fun hashCode(): Int = vertical.hashCode()
}

/** [paint] 必须与绘制时传入的是同一个，排版会沿用它的颜色 */
internal class CardLyrics(
    override val text: String,
    private val maxWidth: Int,
    paint: TextPaint
) : SideIslandLyrics {
    private val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, maxWidth)
        .setBreakStrategy(LineBreaker.BREAK_STRATEGY_BALANCED)
        .setLineSpacing(0f, CARD_LINE_SPACING)
        .setIncludePad(false)
        .setMaxLines(CARD_MAX_LINES)
        .setEllipsize(TextUtils.TruncateAt.END)
        .build()
    private val lineLeft = (0 until layout.lineCount).minOfOrNull(layout::getLineLeft) ?: 0f

    override val width: Float =
        ceil(((0 until layout.lineCount).maxOfOrNull(layout::getLineRight) ?: 0f) - lineLeft)
    override val height: Float = layout.height.toFloat()

    override fun draw(canvas: Canvas, area: RectF, paint: TextPaint, ink: LyricInk) {
        val fade = paint.textSize * if (ink.wordTimed) WORD_FADE_EM else LINE_FADE_EM
        canvas.withTranslation(area.left - lineLeft, area.top) {
            for (line in 0 until layout.lineCount) {
                paint.colorLine(line, ink, fade)
                withClip(
                    layout.getLineLeft(line), layout.getLineTop(line).toFloat(),
                    layout.getLineRight(line), layout.getLineBottom(line).toFloat()
                ) { layout.draw(this) }
            }
        }
        paint.shader = null
    }

    private fun TextPaint.colorLine(line: Int, ink: LyricInk, fade: Float) {
        val start = layout.getLineStart(line)
        val end = layout.getLineEnd(line)
        shader = null
        when {
            ink.sungCharacters >= end -> color = ink.sung
            ink.sungCharacters <= start -> color = ink.unsung
            else -> {
                val leftToRight = layout.getParagraphDirection(line) == Layout.DIR_LEFT_TO_RIGHT
                val edge = sungEdge(line, end, ink.sungCharacters, leftToRight)
                val from = if (leftToRight) edge - fade else edge + fade
                color = Color.WHITE
                shader = LinearGradient(from, 0f, edge, 0f, ink.sung, ink.unsung, Shader.TileMode.CLAMP)
            }
        }
    }

    private fun sungEdge(line: Int, lineEnd: Int, sungCharacters: Float, leftToRight: Boolean): Float {
        val index = floor(sungCharacters).toInt()
        val current = layout.getPrimaryHorizontal(index)
        val next = when {
            index + 1 < lineEnd -> layout.getPrimaryHorizontal(index + 1)
            leftToRight -> layout.getLineRight(line)
            else -> layout.getLineLeft(line)
        }
        return lerp(current, next, sungCharacters - index)
    }

    override fun equals(other: Any?): Boolean =
        other is CardLyrics && other.text == text && other.maxWidth == maxWidth

    override fun hashCode(): Int = 31 * text.hashCode() + maxWidth
}

internal fun VerticalPiece.sungFraction(sungCharacters: Float): Float =
    if (end <= start) {
        if (sungCharacters >= start) 1f else 0f
    } else {
        ((sungCharacters - start) / (end - start)).coerceIn(0f, 1f)
    }

internal fun VerticalColumn.sungLength(sungCharacters: Float): Float {
    val current = pieces.lastOrNull { sungCharacters > it.start } ?: return 0f
    return current.offset + current.advance * current.sungFraction(sungCharacters)
}

private fun singingPop(piece: VerticalPiece, sungCharacters: Float): Float {
    val fraction = piece.sungFraction(sungCharacters)
    if (fraction <= 0f || fraction >= 1f) return 1f
    return 1f + SINGING_POP * sin(fraction * PI).toFloat()
}

/** 渐变写在画布坐标里；横躺的文字画布转了 90 度，纵向的渐变要换算成横向 */
private fun TextPaint.colorAlong(
    ink: LyricInk,
    top: Float,
    bottom: Float,
    sungUntil: Float,
    fade: Float,
    sideways: Boolean,
    centerX: Float
) {
    shader = null
    when {
        sungUntil >= bottom -> color = ink.sung
        sungUntil <= top -> color = ink.unsung
        else -> {
            color = Color.WHITE
            val from = maxOf(sungUntil - fade, top)
            shader = if (sideways) {
                LinearGradient(
                    centerX + from - top, 0f, centerX + sungUntil - top, 0f,
                    ink.sung, ink.unsung, Shader.TileMode.CLAMP
                )
            } else {
                LinearGradient(0f, from, 0f, sungUntil, ink.sung, ink.unsung, Shader.TileMode.CLAMP)
            }
        }
    }
}
