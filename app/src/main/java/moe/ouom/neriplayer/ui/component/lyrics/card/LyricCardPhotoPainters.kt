package moe.ouom.neriplayer.ui.component.lyrics.card

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SweepGradient
import androidx.core.graphics.withClip

/** 以图片为主的版式：封面铺底、海报、拍立得、唱片。 */

private const val Margin = 88f

private fun fullCard(height: Float) = RectF(0f, 0f, CardWidth, height)

private const val CustomColorTint = 0.55f
private const val DarkEnough = 0.36f
private const val VeryBright = 0.86f
private const val StrongestVeil = 0.74f

private fun backdropBrightness(input: LyricCardInput): Float {
    val custom = input.customColor ?: return input.assets.brightness
    return input.assets.brightness * (1f - CustomColorTint) + custom.brightness * CustomColorTint
}

/** 封面越亮，盖上去的主色深色就越厚；只压黑的话，白底封面会变成一片灰，字也看不清。 */
internal fun coverVeil(brightness: Float): Float =
    ((brightness - DarkEnough) / (VeryBright - DarkEnough)).coerceIn(0f, 1f) * StrongestVeil

/** 模糊封面铺满整张，歌词压在上面，底部是封面和歌名。 */
internal object CoverCardPainter : LyricCardPainter {
    private const val ThumbSize = 116f
    private const val TitleSize = 40f

    override fun plan(input: LyricCardInput, fixedHeight: Float?, artScale: Float): LyricCardPlan = LyricCardPlan(
        top = 132f,
        below = when {
            input.style.showSongInfo -> Margin + ThumbSize + 92f
            input.style.showBrand -> Margin + 110f
            else -> 132f
        },
        left = Margin,
        textSize = 68f,
        ink = Color.WHITE,
        minHeight = CardWidth
    )

    override fun draw(canvas: Canvas, input: LyricCardInput, height: Float, plan: LyricCardPlan) {
        val card = fullCard(height)
        val backdrop = input.assets.backdrop(input.style.blurPercent)
        if (backdrop != null) {
            canvas.drawCropped(backdrop, card)
            input.customColor?.let { canvas.drawRect(card, fillPaint(it.withAlpha(CustomColorTint))) }
            canvas.drawRect(card, fillPaint(input.accent.toned(0.2f, 0.25f..0.6f).withAlpha(coverVeil(backdropBrightness(input)))))
        } else {
            canvas.drawVerticalGradient(
                card, intArrayOf(input.accent.toned(0.46f, 0.3f..0.65f), input.accent.toned(0.2f, 0.3f..0.65f))
            )
        }
        canvas.drawVerticalGradient(
            card,
            intArrayOf(Color.BLACK.withAlpha(0.3f), Color.BLACK.withAlpha(0.34f), Color.BLACK.withAlpha(0.62f)),
            floatArrayOf(0f, 0.55f, 1f)
        )
        drawFooter(canvas, input, height)
    }

    private fun drawFooter(canvas: Canvas, input: LyricCardInput, height: Float) {
        if (!input.style.showSongInfo) {
            canvas.drawBrand(input, Margin, height - Margin, Color.WHITE, BrandAnchor.START)
            return
        }
        val top = height - Margin - ThumbSize
        canvas.drawArtwork(input, RectF(Margin, top, Margin + ThumbSize, top + ThumbSize), 22f)
        val textLeft = Margin + ThumbSize + 30f
        val brand = brandWidth(input)
        val textWidth = CardWidth - Margin - textLeft - if (brand > 0f) brand + 40f else 0f
        canvas.drawSongText(
            input, textLeft, top + (ThumbSize - songTextHeight(TitleSize)) / 2f, textWidth, Color.WHITE, TitleSize
        )
        canvas.drawBrand(input, CardWidth - Margin, top + ThumbSize / 2f, Color.WHITE, BrandAnchor.END)
    }
}

/** 图片占上半张，向下融进取自封面的深色，歌词接在下面。 */
internal object PosterCardPainter : LyricCardPainter {
    private const val TitleSize = 40f

    private fun background(input: LyricCardInput) = input.customColor ?: input.accent.toned(0.17f, 0.25f..0.6f)

    override fun plan(input: LyricCardInput, fixedHeight: Float?, artScale: Float): LyricCardPlan {
        val artHeight = minOf(CardWidth, (fixedHeight ?: Float.MAX_VALUE) * 0.58f) * artScale
        return LyricCardPlan(
            top = artHeight - 72f,
            below = when {
                input.style.showSongInfo -> Margin + songTextHeight(TitleSize) + 72f
                input.style.showBrand -> Margin + 90f
                else -> 112f
            },
            left = Margin,
            textSize = 62f,
            ink = inkOn(background(input)),
            gravity = 0.4f,
            art = RectF(0f, 0f, CardWidth, artHeight)
        )
    }

    override fun draw(canvas: Canvas, input: LyricCardInput, height: Float, plan: LyricCardPlan) {
        val background = background(input)
        val ink = inkOn(background)
        canvas.drawColor(background)
        plan.art?.let { art ->
            canvas.drawArtwork(input, art, 0f)
            canvas.drawVerticalGradient(
                RectF(0f, art.height() * 0.56f, CardWidth, art.bottom + 1f),
                intArrayOf(background.withAlpha(0f), background.withAlpha(0.66f), background),
                floatArrayOf(0f, 0.6f, 1f)
            )
        }
        if (input.style.showSongInfo) {
            val infoHeight = songTextHeight(TitleSize)
            val top = height - Margin - infoHeight
            val brand = brandWidth(input)
            val width = CardWidth - Margin * 2f - if (brand > 0f) brand + 40f else 0f
            canvas.drawSongText(input, Margin, top, width, ink, TitleSize)
            canvas.drawBrand(input, CardWidth - Margin, top + infoHeight / 2f, ink, BrandAnchor.END)
        } else {
            canvas.drawBrand(input, Margin, height - Margin, ink, BrandAnchor.START)
        }
    }
}

/** 拍立得：白色相纸，照片下面留白写歌词。 */
internal object InstantCardPainter : LyricCardPainter {
    private const val Side = 92f
    private const val Frame = 44f
    private const val PaperTop = 96f
    private const val CaptionSize = 30f
    private val Paper = Color.rgb(253, 252, 249)
    private val PaperInk = Color.rgb(44, 42, 46)

    private fun background(input: LyricCardInput) = input.customColor ?: input.accent.toned(0.8f, 0.18f..0.42f)

    private fun photo(cardHeight: Float?, scale: Float): RectF {
        val side = CardWidth - (Side + Frame) * 2f
        val photoHeight = minOf(side, (cardHeight ?: Float.MAX_VALUE) * 0.44f) * scale
        return RectF(Side + Frame, PaperTop + Frame, CardWidth - Side - Frame, PaperTop + Frame + photoHeight)
    }

    private fun outerBottom(input: LyricCardInput) = if (input.style.showBrand) 128f else PaperTop

    override fun plan(input: LyricCardInput, fixedHeight: Float?, artScale: Float): LyricCardPlan {
        val photo = photo(fixedHeight, artScale)
        return LyricCardPlan(
            top = photo.bottom + 58f,
            below = outerBottom(input) + if (input.style.showSongInfo) 138f else 64f,
            left = Side + Frame + 12f,
            textSize = 50f,
            ink = PaperInk,
            art = photo
        )
    }

    override fun draw(canvas: Canvas, input: LyricCardInput, height: Float, plan: LyricCardPlan) {
        val background = background(input)
        canvas.drawColor(background)
        val paper = RectF(Side, PaperTop, CardWidth - Side, height - outerBottom(input))
        canvas.drawRaised(paper, 10f, Paper, blur = 46f, drop = 20f, shade = 0.24f)
        plan.art?.let { canvas.drawArtwork(input, it, 4f) }
        if (input.style.showSongInfo) {
            val paint = cardTextPaint(input.typeface, CaptionSize, PaperInk.withAlpha(0.56f))
            canvas.drawCardLine(
                listOf(input.content.title, input.content.artist).filter(String::isNotBlank).joinToString(" · "),
                CardWidth / 2f, paper.bottom - 52f, paper.width() - Frame * 2f, paint, center = true
            )
        }
        canvas.drawBrand(input, CardWidth / 2f, height - 66f, inkOn(background), BrandAnchor.CENTER)
    }
}

/** 唱片从封套里露出半张，歌词写在下面。 */
internal object VinylCardPainter : LyricCardPainter {
    private const val SleeveTop = 124f
    private const val DiscPeek = 0.4f
    private const val TitleSize = 38f
    private val DiscBlack = Color.rgb(20, 20, 22)

    private fun sleeve(cardHeight: Float?, scale: Float): RectF {
        val size = minOf(600f, (cardHeight ?: Float.MAX_VALUE) * 0.42f) * scale
        val left = (CardWidth - size * (1f + DiscPeek)) / 2f
        return RectF(left, SleeveTop, left + size, SleeveTop + size)
    }

    private fun dark(input: LyricCardInput) = input.customColor ?: input.accent.toned(0.2f, 0.22f..0.5f)

    override fun plan(input: LyricCardInput, fixedHeight: Float?, artScale: Float): LyricCardPlan {
        val sleeve = sleeve(fixedHeight, artScale)
        return LyricCardPlan(
            top = sleeve.bottom + 92f * artScale.coerceAtLeast(0.6f),
            below = 84f + (if (input.style.showSongInfo) songTextHeight(TitleSize) + 64f else 0f) +
                if (input.style.showBrand) 74f else 0f,
            left = Margin,
            textSize = 56f,
            ink = inkOn(dark(input)),
            art = sleeve
        )
    }

    override fun draw(canvas: Canvas, input: LyricCardInput, height: Float, plan: LyricCardPlan) {
        val base = dark(input)
        val ink = inkOn(base)
        canvas.drawColor(base)
        canvas.drawVerticalGradient(
            fullCard(height), intArrayOf(Color.WHITE.withAlpha(0.09f), Color.WHITE.withAlpha(0f)), floatArrayOf(0f, 0.6f)
        )
        plan.art?.let { sleeve ->
            val radius = sleeve.width() * 0.47f
            drawDisc(canvas, input, sleeve.right + sleeve.width() * DiscPeek - radius, sleeve.centerY(), radius, base)
            canvas.drawRaised(sleeve, 14f, base, blur = 40f, drop = 14f, shade = 0.42f)
            canvas.drawArtwork(input, sleeve, 14f)
        }

        var bottom = height - 84f
        if (input.style.showBrand) {
            canvas.drawBrand(input, CardWidth / 2f, bottom - 14f, ink, BrandAnchor.CENTER)
            bottom -= 74f
        }
        if (input.style.showSongInfo) {
            val top = bottom - songTextHeight(TitleSize)
            canvas.drawSongText(input, CardWidth / 2f, top, CardWidth - Margin * 2f, ink, TitleSize, center = true)
        }
    }

    private fun drawDisc(canvas: Canvas, input: LyricCardInput, x: Float, y: Float, radius: Float, hole: Int) {
        val disc = fillPaint(DiscBlack).apply { setShadowLayer(36f, 0f, 14f, Color.BLACK.withAlpha(0.4f)) }
        canvas.drawCircle(x, y, radius, disc)
        val groove = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f
            color = Color.WHITE.withAlpha(0.07f)
        }
        val label = radius * 0.36f
        var ring = label + 14f
        while (ring < radius - 6f) {
            canvas.drawCircle(x, y, ring, groove)
            ring += 9f
        }
        // 两道对称的反光，看起来才像唱片而不是黑色圆片
        val shine = Color.WHITE.withAlpha(0.16f)
        val none = Color.WHITE.withAlpha(0f)
        canvas.drawCircle(x, y, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = SweepGradient(
                x, y,
                intArrayOf(none, shine, none, none, shine, none, none),
                floatArrayOf(0.04f, 0.12f, 0.2f, 0.54f, 0.62f, 0.7f, 1f)
            )
        })
        canvas.withClip(Path().apply { addCircle(x, y, label, Path.Direction.CW) }) {
            canvas.drawArtwork(input, RectF(x - label, y - label, x + label, y + label), 0f)
        }
        canvas.drawCircle(x, y, 11f, fillPaint(hole))
    }
}
