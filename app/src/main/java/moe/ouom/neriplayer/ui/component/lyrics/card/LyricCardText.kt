package moe.ouom.neriplayer.ui.component.lyrics.card

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.graphics.withTranslation
import kotlin.math.roundToInt
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardAlign

internal data class LyricCardLine(val text: String, val translation: String? = null)

/** 歌词在图片里的写法，长度单位都是 1080 宽的画布坐标。 */
internal class LyricTextStyle(
    val typeface: Typeface,
    val size: Float,
    val ink: Int,
    val align: LyricCardAlign
)

/** 排好版的一段歌词。[cut] 表示放不下，末尾已经换成省略号；[textScale] 是字号缩到了原来的多少。 */
internal class LyricBlock(private val parts: List<Part>, val cut: Boolean, val textScale: Float) {
    internal class Part(val layout: StaticLayout, val top: Float) {
        val bottom: Float get() = top + layout.height
    }

    val height: Float = parts.lastOrNull()?.bottom ?: 0f

    fun draw(canvas: Canvas) = parts.forEach { part ->
        canvas.withTranslation(y = part.top) { part.layout.draw(this) }
    }
}

private const val LineSpacing = 1.24f
private const val LineGap = 0.52f
private const val TranslationScale = 0.56f
private const val TranslationGap = 0.2f
private const val TranslationAlpha = 0.72f
private const val ShrinkStep = 0.93f
private const val MinTextSize = 34f
private const val MinTranslationSize = 23f
private const val Ellipsis = "…"

/** 先按想要的字号排，放不下就逐级缩小；缩到最小还放不下，保留前面能放下的并以省略号收尾。 */
internal fun layoutLyricBlock(lines: List<LyricCardLine>, style: LyricTextStyle, width: Float, room: Float): LyricBlock {
    var size = style.size
    while (true) {
        val parts = stackLines(lines, style, size, width.roundToInt())
        val scale = size / style.size
        if (parts.isEmpty() || parts.last().bottom <= room) return LyricBlock(parts, cut = false, scale)
        val smaller = size * ShrinkStep
        if (smaller < MinTextSize) {
            return LyricBlock(cutToFit(lines, parts, style, size, width.roundToInt(), room), cut = true, scale)
        }
        size = smaller
    }
}

private fun stackLines(
    lines: List<LyricCardLine>,
    style: LyricTextStyle,
    size: Float,
    width: Int
): List<LyricBlock.Part> = buildList {
    var top = 0f
    lines.forEachIndexed { index, line ->
        if (index > 0) top += size * LineGap
        val main = lyricLayout(line.text, style, size, 1f, width)
        add(LyricBlock.Part(main, top))
        top += main.height
        val translation = line.translation?.takeIf(String::isNotBlank) ?: return@forEachIndexed
        top += size * TranslationGap
        val secondSize = (size * TranslationScale).coerceAtLeast(minOf(MinTranslationSize, size))
        val second = lyricLayout(translation, style, secondSize, TranslationAlpha, width)
        add(LyricBlock.Part(second, top))
        top += second.height
    }
}

private fun cutToFit(
    lines: List<LyricCardLine>,
    parts: List<LyricBlock.Part>,
    style: LyricTextStyle,
    size: Float,
    width: Int,
    room: Float
): List<LyricBlock.Part> {
    val ending = lyricLayout(Ellipsis, style, size, 1f, width)
    val kept = parts.takeWhile { it.bottom + ending.height <= room }
    if (kept.isNotEmpty()) return kept + LyricBlock.Part(ending, kept.last().bottom)
    val lineHeight = (ending.height * LineSpacing).coerceAtLeast(1f)
    val maxLines = lyricShareCardMaxLinesForHeight(room.toInt().coerceAtLeast(1), lineHeight, 0f)
    val first = lyricLayout(lines.first().text, style, size, 1f, width, maxLines)
    return listOf(LyricBlock.Part(first, 0f))
}

// Lint 只认安卓 10 才有的 LineBreaker 常量，最低支持的安卓 9 上要用 Layout 里同值的这一组
@SuppressLint("WrongConstant")
private fun lyricLayout(
    text: String,
    style: LyricTextStyle,
    size: Float,
    alpha: Float,
    width: Int,
    maxLines: Int = Int.MAX_VALUE
): StaticLayout {
    val centered = style.align == LyricCardAlign.CENTER
    val paint = cardTextPaint(style.typeface, size, style.ink.withAlpha(alpha))
    return StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
        .setAlignment(if (centered) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
        .setBreakStrategy(if (centered) Layout.BREAK_STRATEGY_BALANCED else Layout.BREAK_STRATEGY_HIGH_QUALITY)
        .setLineSpacing(0f, LineSpacing)
        .setIncludePad(false)
        .setMaxLines(maxLines)
        .setEllipsize(TextUtils.TruncateAt.END)
        .build()
}

internal fun lyricShareCardMaxLinesForHeight(maxHeight: Int, lineHeight: Float, lineSpacingExtra: Float): Int {
    require(maxHeight > 0) { "Maximum lyric card height must be positive" }
    require(lineHeight > 0f) { "Lyric card line height must be positive" }
    require(lineSpacingExtra >= 0f) { "Lyric card line spacing must not be negative" }
    return ((maxHeight + lineSpacingExtra) / (lineHeight + lineSpacingExtra)).toInt().coerceAtLeast(1)
}

internal fun cardTextPaint(typeface: Typeface, size: Float, color: Int): TextPaint =
    TextPaint(TextPaint.ANTI_ALIAS_FLAG or TextPaint.SUBPIXEL_TEXT_FLAG).apply {
        this.typeface = typeface
        textSize = size
        this.color = color
    }

/** 单行文字，超出就省略。[center] 时 [x] 是中线，否则是左边。 */
internal fun Canvas.drawCardLine(
    text: String,
    x: Float,
    baseline: Float,
    maxWidth: Float,
    paint: TextPaint,
    center: Boolean = false
) {
    val shown = TextUtils.ellipsize(text, paint, maxWidth, TextUtils.TruncateAt.END).toString()
    drawText(shown, if (center) x - paint.measureText(shown) / 2f else x, baseline, paint)
}
