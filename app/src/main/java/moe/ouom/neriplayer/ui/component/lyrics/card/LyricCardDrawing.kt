package moe.ouom.neriplayer.ui.component.lyrics.card

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.graphics.withClip
import kotlin.math.roundToInt

/** 各版式共用的零件：封面、歌名、标识。 */

private const val BrandText = "NeriPlayer"
private const val BrandIconSize = 38f
private const val BrandTextSize = 27f
private const val BrandGap = 12f
private const val BrandAlpha = 0.62f
internal const val SecondaryAlpha = 0.7f

private val sansSemiBold: Typeface = Typeface.create(Typeface.SANS_SERIF, 600, false)

internal fun fillPaint(color: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

private fun bitmapPaint() = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

internal fun Canvas.drawVerticalGradient(rect: RectF, colors: IntArray, stops: FloatArray? = null) {
    drawRect(
        rect,
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = LinearGradient(0f, rect.top, 0f, rect.bottom, colors, stops, Shader.TileMode.CLAMP)
        }
    )
}

/** 居中裁切铺满 [target]，不拉伸变形。 */
internal fun Canvas.drawCropped(bitmap: Bitmap, target: RectF) {
    val wanted = target.width() / target.height()
    val actual = bitmap.width.toFloat() / bitmap.height
    val width = if (actual > wanted) bitmap.height * wanted else bitmap.width.toFloat()
    val height = if (actual > wanted) bitmap.height.toFloat() else bitmap.width / wanted
    val left = (bitmap.width - width) / 2f
    val top = (bitmap.height - height) / 2f
    val source = Rect(left.roundToInt(), top.roundToInt(), (left + width).roundToInt(), (top + height).roundToInt())
    drawBitmap(bitmap, source, target, bitmapPaint())
}

/** 封面；没有图片时用取色底加歌名首字，不留空洞。 */
internal fun Canvas.drawArtwork(input: LyricCardInput, target: RectF, radius: Float) {
    val shape = Path().apply { addRoundRect(target, radius, radius, Path.Direction.CW) }
    withClip(shape) {
        val art = input.assets.art
        if (art != null) {
            drawCropped(art, target)
            return@withClip
        }
        val base = input.assets.seed
        drawVerticalGradient(target, intArrayOf(base.toned(0.62f, 0.3f..0.7f), base.toned(0.4f, 0.3f..0.7f)))
        val initial = input.content.title.trim().take(1)
        val paint = cardTextPaint(sansSemiBold, target.height() * 0.42f, Color.WHITE.withAlpha(0.9f))
        val baseline = target.centerY() - (paint.ascent() + paint.descent()) / 2f
        drawCardLine(initial, target.centerX(), baseline, target.width(), paint, center = true)
    }
}

/** 带投影的圆角底板。 */
internal fun Canvas.drawRaised(target: RectF, radius: Float, color: Int, blur: Float, drop: Float, shade: Float) {
    val paint = fillPaint(color).apply { setShadowLayer(blur, 0f, drop, Color.BLACK.withAlpha(shade)) }
    drawRoundRect(target, radius, radius, paint)
}

/** 歌名在上、歌手在下。[x] 在 [center] 时是中线。返回值是文字块底部。 */
internal fun Canvas.drawSongText(
    input: LyricCardInput,
    x: Float,
    top: Float,
    maxWidth: Float,
    ink: Int,
    titleSize: Float,
    center: Boolean = false,
    typeface: Typeface = sansSemiBold
) {
    val title = cardTextPaint(typeface, titleSize, ink)
    val artist = cardTextPaint(Typeface.SANS_SERIF, titleSize * 0.76f, ink.withAlpha(SecondaryAlpha))
    val titleBaseline = top - title.ascent()
    drawCardLine(input.content.title, x, titleBaseline, maxWidth, title, center)
    drawCardLine(input.content.artist, x, titleBaseline + title.descent() + titleSize * 0.22f - artist.ascent(), maxWidth, artist, center)
}

/** 上面那段文字的总高，用来和旁边的封面对齐。 */
internal fun songTextHeight(titleSize: Float): Float {
    val title = cardTextPaint(sansSemiBold, titleSize, Color.WHITE)
    val artist = cardTextPaint(Typeface.SANS_SERIF, titleSize * 0.76f, Color.WHITE)
    return title.descent() - title.ascent() + titleSize * 0.22f + artist.descent() - artist.ascent()
}

internal enum class BrandAnchor { START, CENTER, END }

/** 软件标识，[centerY] 是图标和文字共同的中线。 */
internal fun Canvas.drawBrand(input: LyricCardInput, x: Float, centerY: Float, ink: Int, anchor: BrandAnchor) {
    if (!input.style.showBrand) return
    val paint = cardTextPaint(sansSemiBold, BrandTextSize, ink.withAlpha(BrandAlpha))
    val icon = input.assets.brandIcon
    val iconWidth = if (icon == null) 0f else BrandIconSize + BrandGap
    val width = iconWidth + paint.measureText(BrandText)
    val left = when (anchor) {
        BrandAnchor.START -> x
        BrandAnchor.CENTER -> x - width / 2f
        BrandAnchor.END -> x - width
    }
    if (icon != null) {
        val target = RectF(left, centerY - BrandIconSize / 2f, left + BrandIconSize, centerY + BrandIconSize / 2f)
        drawBitmap(icon, null, target, bitmapPaint().apply { alpha = 220 })
    }
    drawText(BrandText, left + iconWidth, centerY - (paint.ascent() + paint.descent()) / 2f, paint)
}

internal fun brandWidth(input: LyricCardInput): Float =
    if (!input.style.showBrand) 0f
    else BrandIconSize + BrandGap + cardTextPaint(sansSemiBold, BrandTextSize, Color.WHITE).measureText(BrandText)
