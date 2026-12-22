package moe.ouom.neriplayer.ui.component.lyrics.card

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.withClip
import kotlin.random.Random

/** 以文字为主的版式：信笺、纯色大字、票根。 */

/** 信笺：双线边框、引号和一条短横线，没有图片。 */
internal object LetterCardPainter : LyricCardPainter {
    private val Paper = Color.rgb(247, 243, 234)
    private const val TitleSize = 34f
    private const val FootBottom = 118f

    private fun background(input: LyricCardInput) = input.customColor ?: Paper

    override fun plan(input: LyricCardInput, fixedHeight: Float?, artScale: Float): LyricCardPlan = LyricCardPlan(
        top = 292f,
        below = FootBottom + (if (input.style.showBrand) 66f else 0f) +
            if (input.style.showSongInfo) songTextHeight(TitleSize) + 142f else 40f,
        left = 148f,
        textSize = 54f,
        ink = inkOn(background(input)),
        minHeight = CardWidth
    )

    override fun draw(canvas: Canvas, input: LyricCardInput, height: Float, plan: LyricCardPlan) {
        val background = background(input)
        val ink = inkOn(background)
        canvas.drawColor(background)
        drawFrame(canvas, height, inset = 46f, stroke = 2.4f, color = ink.withAlpha(0.3f))
        drawFrame(canvas, height, inset = 58f, stroke = 1.2f, color = ink.withAlpha(0.2f))

        val accent = if (input.customColor == null) input.assets.seed.toned(0.42f, 0.3f..0.6f) else ink
        val quote = cardTextPaint(Typeface.create(Typeface.SERIF, Typeface.BOLD), 190f, accent.withAlpha(0.85f))
        canvas.drawCardLine("“", CardWidth / 2f, 296f, CardWidth, quote, center = true)

        var bottom = height - FootBottom
        if (input.style.showBrand) {
            canvas.drawBrand(input, CardWidth / 2f, bottom - 10f, ink, BrandAnchor.CENTER)
            bottom -= 66f
        }
        if (input.style.showSongInfo) {
            val top = bottom - songTextHeight(TitleSize)
            canvas.drawSongText(
                input, CardWidth / 2f, top, CardWidth - 300f, ink, TitleSize, center = true, typeface = Typeface.SERIF
            )
            canvas.drawRect(CardWidth / 2f - 34f, top - 48f, CardWidth / 2f + 34f, top - 45.5f, fillPaint(ink.withAlpha(0.45f)))
        }
    }

    private fun drawFrame(canvas: Canvas, height: Float, inset: Float, stroke: Float, color: Int) {
        val paint = fillPaint(color).apply {
            style = Paint.Style.STROKE
            strokeWidth = stroke
        }
        canvas.drawRect(inset, inset, CardWidth - inset, height - inset, paint)
    }
}

/** 纯色底配大字，歌名在最上面。 */
internal object SolidCardPainter : LyricCardPainter {
    private const val Margin = 88f
    private const val ThumbSize = 108f
    private const val TitleSize = 38f

    private fun background(input: LyricCardInput) = input.customColor ?: input.accent.toned(0.4f, 0.32f..0.68f)

    override fun plan(input: LyricCardInput, fixedHeight: Float?, artScale: Float): LyricCardPlan = LyricCardPlan(
        top = if (input.style.showSongInfo) Margin + ThumbSize + 84f else 124f,
        below = if (input.style.showBrand) Margin + 92f else 124f,
        left = Margin,
        textSize = 82f,
        ink = inkOn(background(input)),
        minHeight = 900f,
        gravity = 0.4f
    )

    override fun draw(canvas: Canvas, input: LyricCardInput, height: Float, plan: LyricCardPlan) {
        val background = background(input)
        val ink = inkOn(background)
        canvas.drawColor(background)
        if (input.style.showSongInfo) {
            canvas.drawArtwork(input, RectF(Margin, Margin, Margin + ThumbSize, Margin + ThumbSize), 20f)
            val textLeft = Margin + ThumbSize + 28f
            val top = Margin + (ThumbSize - songTextHeight(TitleSize)) / 2f
            canvas.drawSongText(input, textLeft, top, CardWidth - Margin - textLeft, ink, TitleSize)
        }
        canvas.drawBrand(input, Margin, height - Margin, ink, BrandAnchor.START)
    }
}

/** 票根：上面是图片，撕口下面是歌名和条码。 */
internal object TicketCardPainter : LyricCardPainter {
    private const val Side = 76f
    private const val Edge = 84f
    private const val Corner = 40f
    private const val Notch = 27f
    private const val StubHeight = 208f
    private const val TitleSize = 38f
    private val Paper = Color.rgb(252, 250, 245)
    private val PaperInk = Color.rgb(36, 34, 40)

    private fun background(input: LyricCardInput) = input.customColor ?: input.accent.toned(0.46f, 0.26f..0.5f)

    override fun plan(input: LyricCardInput, fixedHeight: Float?, artScale: Float): LyricCardPlan {
        val artHeight = minOf(470f, (fixedHeight ?: Float.MAX_VALUE) * 0.32f) * artScale
        val art = RectF(Side, Edge, CardWidth - Side, Edge + artHeight)
        return LyricCardPlan(
            top = art.bottom + 68f * artScale.coerceAtLeast(0.7f),
            below = Edge + StubHeight + 68f * artScale.coerceAtLeast(0.7f),
            left = Side + 64f,
            textSize = 54f,
            ink = PaperInk,
            art = art
        )
    }

    override fun draw(canvas: Canvas, input: LyricCardInput, height: Float, plan: LyricCardPlan) {
        canvas.drawColor(background(input))
        val ticket = RectF(Side, Edge, CardWidth - Side, height - Edge)
        val tear = ticket.bottom - StubHeight
        val shape = ticketShape(ticket, tear)
        canvas.drawPath(shape, fillPaint(Paper).apply { setShadowLayer(40f, 0f, 18f, Color.BLACK.withAlpha(0.24f)) })
        canvas.withClip(shape) { plan.art?.let { canvas.drawArtwork(input, it, 0f) } }
        val dash = fillPaint(PaperInk.withAlpha(0.26f)).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            strokeCap = Paint.Cap.ROUND
            pathEffect = DashPathEffect(floatArrayOf(12f, 14f), 0f)
        }
        canvas.drawLine(ticket.left + Notch + 18f, tear, ticket.right - Notch - 18f, tear, dash)
        drawStub(canvas, input, RectF(ticket.left + 64f, tear, ticket.right - 64f, ticket.bottom))
    }

    private fun ticketShape(ticket: RectF, tear: Float): Path {
        val body = Path().apply { addRoundRect(ticket, Corner, Corner, Path.Direction.CW) }
        val notches = Path().apply {
            addCircle(ticket.left, tear, Notch, Path.Direction.CW)
            addCircle(ticket.right, tear, Notch, Path.Direction.CW)
        }
        return Path().apply { op(body, notches, Path.Op.DIFFERENCE) }
    }

    private fun drawStub(canvas: Canvas, input: LyricCardInput, stub: RectF) {
        val codeWidth = if (input.style.showSongInfo) 236f else stub.width()
        val brandSpace = if (input.style.showBrand) 50f else 0f
        val codeHeight = 78f
        val top = stub.centerY() - (codeHeight + brandSpace) / 2f
        drawBarcode(canvas, input, RectF(stub.right - codeWidth, top, stub.right, top + codeHeight))
        canvas.drawBrand(input, stub.right, top + codeHeight + 34f, PaperInk, BrandAnchor.END)
        if (!input.style.showSongInfo) return
        canvas.drawSongText(
            input, stub.left, stub.centerY() - songTextHeight(TitleSize) / 2f,
            stub.width() - codeWidth - 44f, PaperInk, TitleSize
        )
    }

    /** 只是装饰，但同一首歌每次都是同样的条纹。 */
    private fun drawBarcode(canvas: Canvas, input: LyricCardInput, area: RectF) {
        val random = Random((input.content.title + input.content.artist).hashCode())
        val paint = fillPaint(PaperInk)
        var x = area.left
        while (x < area.right) {
            val bar = (random.nextInt(1, 4) * 2.6f).coerceAtMost(area.right - x)
            canvas.drawRect(x, area.top, x + bar, area.bottom, paint)
            x += bar + random.nextInt(1, 4) * 2.8f
        }
    }
}
