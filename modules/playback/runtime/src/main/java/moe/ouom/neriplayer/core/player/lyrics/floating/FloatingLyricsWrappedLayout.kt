package moe.ouom.neriplayer.core.player.lyrics.floating

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.AlignmentSpan
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance
import androidx.core.graphics.withClip
import androidx.core.graphics.withSave

/** Platform shaping and line breaking are computed once per text, style, alignment or width change. */
internal class FloatingLyricsWrappedLayout(
    text: String,
    widthPx: Int,
    sourcePaint: Paint,
    alignmentFactor: Float,
    private val lineSpacingAdjustmentPx: Float = 0f
) {
    private val paint = TextPaint(sourcePaint)
    private val revealPath = Path()
    private val alignedText = physicallyAlignedText(text, alignmentFactor)
    private val tightenedText = if (lineSpacingAdjustmentPx < 0f) SpannableString.valueOf(alignedText) else null
    private val layout = StaticLayout.Builder.obtain(
        tightenedText ?: alignedText, 0, text.length, paint, widthPx.coerceAtLeast(1)
    )
        .setAlignment(Layout.Alignment.ALIGN_CENTER)
        .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
        .setIncludePad(false)
        .setLineSpacing(lineSpacingAdjustmentPx, 1f)
        .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
        .setMaxLines(MAX_LINES)
        .setEllipsize(TextUtils.TruncateAt.END)
        .build()

    val heightPx: Int get() = layout.height
    val lineCount: Int get() = layout.lineCount

    /** Runs [drawText], which paints with [draw], for the part of the text that has been sung. */
    fun drawRevealed(canvas: Canvas, progress: Float, effectExtentPx: Float, drawText: () -> Unit) {
        val sungRows = progress.coerceIn(0f, 1f) * layout.lineCount
        if (tightenedText != null && progress < 1f) {
            drawTightenedRows(canvas, tightenedText, sungRows, effectExtentPx, drawText)
        } else {
            canvas.withSave {
                clipToSungRows(this, sungRows, effectExtentPx)
                drawText()
            }
        }
    }

    private fun clipToSungRows(canvas: Canvas, sungRows: Float, effectExtentPx: Float) {
        revealPath.rewind()
        for (row in 0 until layout.lineCount) {
            val fraction = (sungRows - row).coerceIn(0f, 1f)
            if (fraction <= 0f) break
            revealPath.addRect(revealedBounds(row, fraction, effectExtentPx), Path.Direction.CW)
        }
        canvas.clipPath(revealPath)
    }

    /**
     * 收紧行距后，上一行 g、y 的下半截会伸进下一行的范围，只靠裁剪会切掉它或提前露出下一行。
     * 所以正在唱的那一行只在自己唱过的范围里画，范围以外只画已经唱完的行。
     */
    private fun drawTightenedRows(
        canvas: Canvas,
        text: SpannableString,
        sungRows: Float,
        effectExtentPx: Float,
        drawText: () -> Unit
    ) {
        val row = sungRows.toInt().coerceAtMost(layout.lineCount - 1)
        val sung = revealedBounds(row, sungRows - row, effectExtentPx)
        if (sungRows > row) {
            canvas.withClip(sung) { drawRowsThrough(row, text, drawText) }
        }
        if (row > 0) {
            canvas.withSave {
                clipToSungRows(this, row.toFloat(), effectExtentPx)
                if (sungRows > row) clipOutRect(sung)
                drawRowsThrough(row - 1, text, drawText)
            }
        }
    }

    // 后面几行只是画成透明，排版不变，已经画出来的字就不会移动
    private fun drawRowsThrough(lastRow: Int, text: SpannableString, drawText: () -> Unit) {
        text.setSpan(HiddenText, layout.getLineEnd(lastRow), text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        drawText()
        text.removeSpan(HiddenText)
    }

    private fun revealedBounds(row: Int, fraction: Float, effectExtentPx: Float): RectF {
        val left = layout.getLineLeft(row)
        val right = layout.getLineRight(row)
        val sungWidth = (right - left) * fraction
        val isRtl = layout.getParagraphDirection(row) < 0
        // 收紧行距后字形会超出这一行的上下边界，要补回收掉的那一段
        val verticalExtentPx = (-lineSpacingAdjustmentPx).coerceAtLeast(0f) + effectExtentPx
        return RectF(
            (if (isRtl) right - sungWidth else left) - effectExtentPx,
            layout.getLineTop(row) - verticalExtentPx,
            (if (isRtl) right else left + sungWidth) + effectExtentPx,
            layout.getLineBottom(row) + verticalExtentPx
        )
    }

    fun draw(canvas: Canvas, sourcePaint: Paint) {
        paint.set(sourcePaint)
        layout.draw(canvas)
    }

    companion object {
        // A bounded block keeps narrow windows and malformed long lyrics from growing without limit.
        const val MAX_LINES = 3
    }
}

private object HiddenText : CharacterStyle(), UpdateAppearance {
    override fun updateDrawState(paint: TextPaint) {
        paint.color = Color.TRANSPARENT
        paint.clearShadowLayer()
    }
}

private fun physicallyAlignedText(text: String, alignmentFactor: Float): CharSequence {
    if (text.isEmpty()) return text
    val physicalDirection = when {
        alignmentFactor < 0.25f -> Layout.DIR_LEFT_TO_RIGHT
        alignmentFactor > 0.75f -> Layout.DIR_RIGHT_TO_LEFT
        else -> return text
    }
    val result = SpannableString(text)
    var start = 0
    while (start < text.length) {
        val newline = text.indexOf('\n', start)
        val end = if (newline < 0) text.length else newline + 1
        val paragraphDirection = if (TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(text, start, end - start)) {
            Layout.DIR_RIGHT_TO_LEFT
        } else {
            Layout.DIR_LEFT_TO_RIGHT
        }
        // Normal/opposite are paragraph-relative, while the setting specifies physical left/right.
        val alignment = if (physicalDirection == paragraphDirection) {
            Layout.Alignment.ALIGN_NORMAL
        } else {
            Layout.Alignment.ALIGN_OPPOSITE
        }
        result.setSpan(AlignmentSpan.Standard(alignment), start, end, Spanned.SPAN_PARAGRAPH)
        start = end
    }
    return result
}
