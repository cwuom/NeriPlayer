package moe.ouom.neriplayer.core.player.lyrics.floating.island

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.withClip
import androidx.core.graphics.withSave
import moe.ouom.neriplayer.common.appicon.AppIconStore
import moe.ouom.neriplayer.core.player.lyrics.floating.LyricClock
import kotlin.math.min
import kotlin.math.roundToInt

private const val TEXT_SIZE_SP = 15f
private const val ISLAND_MARGIN_DP = 6f
private const val SHADOW_ROOM_DP = 6f
private const val COLUMN_PADDING_DP = 10.5f
private const val CARD_PADDING_DP = 13f
private const val CARD_TEXT_WIDTH_DP = 96f
private const val PADDING_TOP_DP = 10f
private const val PADDING_BOTTOM_DP = 13f
private const val ICON_SIZE_DP = 18f
private const val ICON_GAP_DP = 6f
private const val ISLAND_MAX_RADIUS_DP = 18f
private const val HANDLE_WIDTH_DP = 4f
private const val HANDLE_MARGIN_DP = 2f
private const val HANDLE_HEIGHT_DP = 56f
private const val HANDLE_TOUCH_WIDTH_DP = 24f
private const val HANDLE_TOUCH_PADDING_DP = 8f
private const val RIM_WIDTH_DP = 1f
private const val HAIRLINE_WIDTH_DP = 0.5f
private const val SHADOW_RADIUS_DP = 5f
private const val SHADOW_OFFSET_DP = 1f
private const val SHADOW_ALPHA = 0x38
private const val BLUR_RADIUS_DP = 20f
private const val CONTENT_VISIBLE_FROM_EXPANSION = 0.55f
private const val UNSUNG_ALPHA = 0.5f
private const val SINGING_FRAME_MS = 33L
private val RIM_STOPS = floatArrayOf(0f, 0.28f, 0.68f, 1f)

internal data class SideIslandFrame(
    val expansion: Float,
    val width: Float,
    val height: Float,
    val edgeOffset: Float,
    val top: Float
)

@SuppressLint("ViewConstructor")
internal class SideLyricsIslandView(
    context: Context,
    private val onBlurReady: () -> Unit = {}
) : View(context) {
    private var density = resources.displayMetrics.density
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = resolveTextSize()
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val body = RectF()
    private val textArea = RectF()
    private val bodyPath = Path()
    private val emPx get() = textPaint.textSize
    private var verticalLayout = VerticalLyricsLayout(emPx, textPaint::measureText)
    private val icon: Drawable? =
        ContextCompat.getDrawable(context, AppIconStore.notificationIconRes(context))?.mutate()
    private var blur: SideIslandBlur? = null
    private var previousLyrics: SideIslandLyrics? = null
    private var line = SideIslandLine()
    private val singingFrame = Runnable(::invalidate)

    var lyrics: SideIslandLyrics = ColumnLyrics(VerticalLyrics("", emptyList()), emPx)
        private set
    var frame = SideIslandFrame(0f, 0f, 0f, 0f, 0f)
        set(value) {
            field = value
            invalidate()
        }
    var clock = LyricClock()
        set(value) {
            field = value
            if (frame.expansion > 0f) invalidate()
        }
    var textProgress = 1f
        set(value) {
            field = value
            if (value >= 1f) previousLyrics = null
            invalidate()
        }
    var onRightEdge = true
        set(value) {
            field = value
            invalidate()
        }
    var colors = sideIslandColors(null, SideIslandMaterial.Solid)
        set(value) {
            field = value
            invalidate()
        }

    val canBlur: Boolean get() = blur != null
    val marginPx get() = ISLAND_MARGIN_DP * density
    val shadowRoomPx get() = SHADOW_ROOM_DP * density
    val handleWindowWidth get() = (HANDLE_TOUCH_WIDTH_DP * density).toInt()
    val handleWindowHeight get() = ((HANDLE_HEIGHT_DP + 2 * HANDLE_TOUCH_PADDING_DP) * density).toInt()

    private fun resolveTextSize(): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, TEXT_SIZE_SP, resources.displayMetrics)

    fun refreshMetrics() {
        density = resources.displayMetrics.density
        textPaint.textSize = resolveTextSize()
        verticalLayout = VerticalLyricsLayout(emPx, textPaint::measureText)
    }

    fun setLine(nextLine: SideIslandLine, maxHeight: Float) {
        line = nextLine
        invalidate()
        val text = nextLine.text
        val next = if (readsAcross(text)) {
            CardLyrics(text, (CARD_TEXT_WIDTH_DP * density).roundToInt(), textPaint)
        } else {
            ColumnLyrics(verticalLayout.layout(text, (maxHeight - chromeHeight()).coerceAtLeast(emPx)), emPx)
        }
        if (next.text != lyrics.text) {
            previousLyrics = lyrics
            textProgress = 0f
        }
        lyrics = next
        contentDescription = next.text
    }

    fun islandWidth(): Float = lyrics.width + 2 * horizontalPadding(lyrics)

    fun islandHeight(): Float = lyrics.height + chromeHeight()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        blur = SideIslandBlur.create(this, (BLUR_RADIUS_DP * density).roundToInt())
        onBlurReady()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(singingFrame)
        blur = null
        super.onDetachedFromWindow()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            systemGestureExclusionRects = listOf(Rect(0, 0, right - left, bottom - top))
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val expansion = frame.expansion
        val bodyWidth = lerp(HANDLE_WIDTH_DP * density, frame.width, expansion)
        val bodyHeight = lerp(HANDLE_HEIGHT_DP * density, frame.height, expansion)
        val margin = lerp(HANDLE_MARGIN_DP * density, marginPx, expansion)
        val bodyTop = lerp(HANDLE_TOUCH_PADDING_DP * density, shadowRoomPx, expansion)
        val bodyLeft = if (onRightEdge) width - margin - bodyWidth else margin
        body.set(bodyLeft, bodyTop, bodyLeft + bodyWidth, bodyTop + bodyHeight)
        val radius = min(min(bodyWidth, bodyHeight) / 2f, ISLAND_MAX_RADIUS_DP * density)
        drawShadow(canvas, radius, expansion)
        val fill = ColorUtils.blendARGB(colors.handle, colors.body, expansion)
        if (Color.alpha(fill) < 0xFF) blur?.draw(canvas, body, radius, expansion)
        bodyPaint.color = fill
        canvas.drawRoundRect(body, radius, radius, bodyPaint)
        drawRim(canvas, radius, expansion)
        drawContent(canvas, expansion)
    }

    /** 小岛可能是半透明的，影子只画在形状外面，不能透到玻璃里 */
    private fun drawShadow(canvas: Canvas, radius: Float, expansion: Float) {
        val alpha = (SHADOW_ALPHA * expansion).toInt()
        if (alpha == 0) return
        bodyPath.rewind()
        bodyPath.addRoundRect(body, radius, radius, Path.Direction.CW)
        shadowPaint.setShadowLayer(
            SHADOW_RADIUS_DP * density, 0f, SHADOW_OFFSET_DP * density, Color.argb(alpha, 0, 0, 0)
        )
        canvas.withSave {
            clipOutPath(bodyPath)
            drawRoundRect(body, radius, radius, shadowPaint)
        }
    }

    private fun drawRim(canvas: Canvas, radius: Float, expansion: Float) {
        if (expansion <= 0f) return
        val corner = fade(colors.rimCorner, expansion)
        val side = fade(colors.rimSide, expansion)
        strokePaint.shader = LinearGradient(
            body.left, body.top, body.right, body.bottom,
            intArrayOf(corner, side, side, corner), RIM_STOPS, Shader.TileMode.CLAMP
        )
        strokePaint.color = Color.WHITE
        drawStroke(canvas, radius, RIM_WIDTH_DP * density, inset = RIM_WIDTH_DP * density / 2f)
        strokePaint.shader = null
        if (Color.alpha(colors.hairline) == 0) return
        strokePaint.color = fade(colors.hairline, expansion)
        drawStroke(canvas, radius, HAIRLINE_WIDTH_DP * density, inset = -HAIRLINE_WIDTH_DP * density / 2f)
    }

    private fun drawStroke(canvas: Canvas, radius: Float, strokeWidth: Float, inset: Float) {
        strokePaint.strokeWidth = strokeWidth
        body.inset(inset, inset)
        canvas.drawRoundRect(body, radius - inset, radius - inset, strokePaint)
        body.inset(-inset, -inset)
    }

    private fun drawContent(canvas: Canvas, expansion: Float) {
        val visible = (expansion - CONTENT_VISIBLE_FROM_EXPANSION) / (1f - CONTENT_VISIBLE_FROM_EXPANSION)
        if (visible <= 0f) return
        canvas.withClip(body) {
            drawIcon(this, visible)
            previousLyrics?.let { drawLyrics(this, it, visible * (1f - 2f * textProgress), SideIslandLine.ALL_SUNG) }
            val sung = line.sungCharacters(clock.positionAt(SystemClock.elapsedRealtime()))
            drawLyrics(this, lyrics, visible * (2f * textProgress - 1f), sung)
            // 从绘制里排下一帧：熄屏时系统不再绘制，这里也就自然停下
            removeCallbacks(singingFrame)
            if (clock.playing && sung != SideIslandLine.ALL_SUNG) postDelayed(singingFrame, SINGING_FRAME_MS)
        }
    }

    private fun drawIcon(canvas: Canvas, alpha: Float) {
        val drawable = icon ?: return
        val size = ICON_SIZE_DP * density
        val left = lerp(iconLeft(previousLyrics ?: lyrics, size), iconLeft(lyrics, size), textProgress)
        val top = body.top + PADDING_TOP_DP * density
        drawable.setTint(fade(colors.content, alpha))
        drawable.setBounds(left.roundToInt(), top.roundToInt(), (left + size).roundToInt(), (top + size).roundToInt())
        drawable.draw(canvas)
    }

    private fun iconLeft(lyrics: SideIslandLyrics, size: Float): Float =
        if (lyrics is CardLyrics) body.left + horizontalPadding(lyrics) else body.centerX() - size / 2f

    private fun drawLyrics(canvas: Canvas, lyrics: SideIslandLyrics, alpha: Float, sungCharacters: Float) {
        if (alpha <= 0f) return
        val padding = horizontalPadding(lyrics)
        val top = body.top + (PADDING_TOP_DP + ICON_SIZE_DP + ICON_GAP_DP) * density
        textArea.set(body.left + padding, top, body.right - padding, top + lyrics.height)
        val ink = LyricInk(
            sung = fade(colors.content, alpha),
            unsung = fade(colors.content, alpha * UNSUNG_ALPHA),
            sungCharacters = sungCharacters,
            wordTimed = line.wordTimed
        )
        lyrics.draw(canvas, textArea, textPaint, ink)
    }

    private fun horizontalPadding(lyrics: SideIslandLyrics): Float =
        (if (lyrics is CardLyrics) CARD_PADDING_DP else COLUMN_PADDING_DP) * density

    private fun chromeHeight(): Float =
        (PADDING_TOP_DP + ICON_SIZE_DP + ICON_GAP_DP + PADDING_BOTTOM_DP) * density
}

private fun fade(color: Int, fraction: Float): Int =
    ColorUtils.setAlphaComponent(color, (Color.alpha(color) * fraction.coerceIn(0f, 1f)).roundToInt())

internal fun lerp(start: Float, end: Float, fraction: Float): Float = start + (end - start) * fraction
