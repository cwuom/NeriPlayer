package moe.ouom.neriplayer.core.player.lyrics

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import androidx.core.graphics.withSave
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_LYRIC_LINE_SPACING_SCALE
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_RENDER_STYLE_OUTLINE
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_RENDER_STYLE_SHADOW
import moe.ouom.neriplayer.core.player.lyrics.floating.FloatingLyricsWrappedLayout
import moe.ouom.neriplayer.core.player.lyrics.floating.resolveFloatingLyricsLineSpacingAdjustmentPx
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal class AnimatedOutlinedLyricTextView(context: Context) : View(context) {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val baseFillPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val eraseFillPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val edgeMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgeMaskXfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    private val eraseFillXfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    private val smoothInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val linearInterpolator = LinearInterpolator()

    private var lyricText = ""

    // 文本或样式变化时才重新测量；滚动和揭示动画每帧 onDraw 只读缓存，不再 measureText 和分配 FontMetrics
    private var cachedTextWidth = Float.NaN
    private val cachedFontMetrics = Paint.FontMetrics()
    private var fontMetricsValid = false
    private var revealProgress = 1f
    private var alignmentFactor = 0.5f
    private var targetAlignmentFactor = 0.5f
    private var scrollOffset = 0f
    private var playbackActive = false
    private var screenOn = true
    private var renderStyle = FLOATING_LYRICS_RENDER_STYLE_SHADOW
    private var shadowBlurRadiusPx = 0f
    private var shadowOffsetYPx = 0f
    private var appliedStyle: LyricTextStyle? = null
    private var scrollStartRequestId = 0L
    private var revealAnimator: ValueAnimator? = null
    private var alignmentAnimator: ValueAnimator? = null
    private var scrollAnimator: ValueAnimator? = null
    private var edgeMaskShader: LinearGradient? = null
    private var edgeMaskWidthPx = 0f
    private var edgeMaskFadeWidthPx = 0f
    private var wrapLongLines = false
    private var lineSpacingScale = DEFAULT_LYRIC_LINE_SPACING_SCALE
    private var wrappedLayout: FloatingLyricsWrappedLayout? = null
    private var wrappedContentWidth = 0

    init {
        fillPaint.style = Paint.Style.FILL
        baseFillPaint.style = Paint.Style.FILL
        eraseFillPaint.style = Paint.Style.FILL
        outlinePaint.style = Paint.Style.STROKE
        outlinePaint.strokeJoin = Paint.Join.ROUND
        outlinePaint.strokeCap = Paint.Cap.ROUND
        setPadding(dp(3), 0, dp(3), 0)
    }

    fun setLyricText(
        nextText: String,
        revealDurationMs: Long? = null,
        revealAnimationEnabled: Boolean = true
    ) {
        if (lyricText == nextText) {
            return
        }
        lyricText = nextText
        cachedTextWidth = Float.NaN
        wrappedLayout = null
        stopScroll(resetOffset = true)
        requestLayout()
        if (revealAnimationEnabled) {
            startRevealAnimation(revealDurationMs)
        } else {
            showTextWithoutReveal()
        }
    }

    fun setLyricStyle(
        textColor: Int,
        effectColor: Int,
        textSizePx: Float,
        effectWidthPx: Float,
        renderStyle: String,
        bold: Boolean
    ) {
        val nextStyle = LyricTextStyle(
            textColor = textColor,
            effectColor = effectColor,
            textSizePx = textSizePx,
            effectWidthPx = effectWidthPx.coerceAtLeast(0f),
            renderStyle = if (renderStyle == FLOATING_LYRICS_RENDER_STYLE_OUTLINE) {
                FLOATING_LYRICS_RENDER_STYLE_OUTLINE
            } else {
                FLOATING_LYRICS_RENDER_STYLE_SHADOW
            },
            bold = bold
        )
        if (appliedStyle == nextStyle) {
            return
        }
        val metricsChanged = appliedStyle?.let {
            it.textSizePx != nextStyle.textSizePx || it.effectWidthPx != nextStyle.effectWidthPx ||
                it.bold != nextStyle.bold || it.renderStyle != nextStyle.renderStyle
        } != false
        appliedStyle = nextStyle
        if (metricsChanged) wrappedLayout = null
        this.renderStyle = nextStyle.renderStyle
        val typeface = Typeface.create(
            Typeface.DEFAULT,
            if (nextStyle.bold) Typeface.BOLD else Typeface.NORMAL
        )
        val usesOutline = this.renderStyle == FLOATING_LYRICS_RENDER_STYLE_OUTLINE
        val effect = resolveTextEffectMetrics(usesOutline, nextStyle.effectWidthPx, onePx = dp(1))
        shadowBlurRadiusPx = effect.shadowBlurRadiusPx
        shadowOffsetYPx = effect.shadowOffsetYPx
        fillPaint.color = nextStyle.textColor
        fillPaint.textSize = nextStyle.textSizePx
        fillPaint.typeface = typeface
        cachedTextWidth = Float.NaN
        fontMetricsValid = false
        baseFillPaint.color = nextStyle.textColor
        baseFillPaint.textSize = nextStyle.textSizePx
        baseFillPaint.typeface = typeface
        baseFillPaint.clearShadowLayer()
        eraseFillPaint.color = 0xFFFFFFFF.toInt()
        eraseFillPaint.textSize = nextStyle.textSizePx
        eraseFillPaint.typeface = typeface
        eraseFillPaint.clearShadowLayer()
        outlinePaint.color = nextStyle.effectColor
        outlinePaint.textSize = nextStyle.textSizePx
        outlinePaint.typeface = typeface
        outlinePaint.strokeWidth = effect.strokeWidthPx
        if (usesOutline || shadowBlurRadiusPx <= 0f) {
            fillPaint.clearShadowLayer()
            setLayerType(LAYER_TYPE_NONE, null)
        } else {
            fillPaint.setShadowLayer(
                shadowBlurRadiusPx,
                0f,
                shadowOffsetYPx,
                nextStyle.effectColor
            )
            setLayerType(LAYER_TYPE_SOFTWARE, null)
        }
        setPadding(
            effect.horizontalPaddingPx,
            effect.verticalPaddingPx,
            effect.horizontalPaddingPx,
            effect.verticalPaddingPx
        )
        requestLayout()
        invalidate()
        restartScrollAfterLayout()
    }

    fun setAlignmentFactor(nextFactor: Float) {
        val normalized = nextFactor.coerceIn(0f, 1f)
        if (abs(targetAlignmentFactor - normalized) < 0.001f) {
            return
        }
        targetAlignmentFactor = normalized
        if (wrapLongLines) {
            alignmentAnimator?.cancel()
            alignmentFactor = normalized
            wrappedLayout = null
            requestLayout()
            invalidate()
            return
        }
        alignmentAnimator?.cancel()
        alignmentAnimator = ValueAnimator.ofFloat(alignmentFactor, normalized).apply {
            var canceled = false
            duration = 420L
            interpolator = smoothInterpolator
            addUpdateListener { animator ->
                alignmentFactor = animator.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    canceled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!canceled) {
                        alignmentFactor = normalized
                        invalidate()
                    }
                }
            })
            start()
        }
    }

    fun setRevealAnimationEnabled(enabled: Boolean) {
        if (!enabled && revealProgress < 1f) {
            showTextWithoutReveal()
        }
    }

    fun setWrapLongLines(enabled: Boolean) {
        if (wrapLongLines == enabled) return
        wrapLongLines = enabled
        alignmentAnimator?.cancel()
        alignmentFactor = targetAlignmentFactor
        wrappedLayout = null
        stopScroll(resetOffset = true)
        requestLayout()
        invalidate()
        if (!enabled) restartScrollAfterLayout()
    }

    fun setLineSpacingScale(scale: Float) {
        if (lineSpacingScale == scale) return
        lineSpacingScale = scale
        wrappedLayout = null
        requestLayout()
        invalidate()
    }

    val lineSpacingAdjustmentPx: Float
        get() {
            // 缩小行距时只压缩字体行高超出字号的部分，避免直接压缩整行高度。
            val metrics = lyricFontMetrics()
            return resolveFloatingLyricsLineSpacingAdjustmentPx(
                metrics.descent - metrics.ascent, fillPaint.textSize, lineSpacingScale
            )
        }

    fun setPlaybackActive(active: Boolean) {
        if (playbackActive == active) {
            return
        }
        playbackActive = active
        if (active) {
            resumeScrollForPlayback()
        } else {
            scrollStartRequestId += 1
            pauseStartedScroll()
        }
    }

    private fun resumeScrollForPlayback() {
        val animator = scrollAnimator
        if (animator?.isPaused == true) {
            if (screenOn) animator.resume()
        } else {
            restartScrollAfterLayout()
        }
    }

    private fun pauseStartedScroll() {
        scrollAnimator?.takeIf { it.isStarted }?.pause()
    }

    // 熄屏时悬浮歌词不可见，无限滚动动画仍会逐帧重绘；亮屏后从暂停位置继续，可见效果不变
    override fun onScreenStateChanged(screenState: Int) {
        super.onScreenStateChanged(screenState)
        screenOn = screenState != SCREEN_STATE_OFF
        val animator = scrollAnimator
        when {
            !screenOn -> pauseStartedScroll()
            !playbackActive -> Unit
            animator == null -> restartScrollAfterLayout()
            animator.isPaused -> animator.resume()
        }
    }

    internal fun refreshScrollAfterLayout() {
        restartScrollAfterLayout()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw) restartScrollAfterLayout()
    }

    fun preferredMeasuredHeightPx(): Int {
        val fontMetrics = lyricFontMetrics()
        val textHeight = fontMetrics.descent - fontMetrics.ascent
        return ceil(textHeight + outlinePaint.strokeWidth + paddingTop + paddingBottom)
            .toInt()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (wrapLongLines) {
            measureWrappedText(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val textWidth = lyricTextWidth().takeIf { it > 0f } ?: 1f
        val fontMetrics = lyricFontMetrics()
        val textHeight = fontMetrics.descent - fontMetrics.ascent
        val desiredWidth = ceil(textWidth + outlinePaint.strokeWidth * 2f + paddingLeft + paddingRight)
            .toInt()
        val desiredHeight = ceil(textHeight + outlinePaint.strokeWidth + paddingTop + paddingBottom)
            .toInt()
        setMeasuredDimension(
            resolveSize(desiredWidth, widthMeasureSpec),
            resolveSize(desiredHeight, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (lyricText.isBlank()) {
            return
        }
        if (revealProgress <= 0f) {
            return
        }
        if (wrapLongLines) {
            drawWrappedText(canvas)
            return
        }
        val outlineWidth = outlinePaint.strokeWidth
        val contentLeft = paddingLeft + outlineWidth
        val contentRight = width - paddingRight - outlineWidth
        val contentWidth = (contentRight - contentLeft).coerceAtLeast(1f)
        val fullTextWidth = lyricTextWidth()
        val overflow = (fullTextWidth - contentWidth).coerceAtLeast(0f)
        val edgeMaskProgress = resolveEdgeMaskProgress(
            scrollOffsetPx = scrollOffset,
            overflowPx = overflow,
            activationDistancePx = dp(EDGE_MASK_ACTIVATION_DISTANCE_DP).toFloat(),
            transitionDistancePx = dp(EDGE_MASK_TRANSITION_DISTANCE_DP).toFloat()
        )
        val baseX = if (fullTextWidth <= contentWidth) {
            contentLeft + (contentWidth - fullTextWidth) * alignmentFactor
        } else {
            contentLeft - scrollOffset
        }
        val fontMetrics = lyricFontMetrics()
        val contentHeight = (height - paddingTop - paddingBottom).coerceAtLeast(1)
        val textHeight = fontMetrics.descent - fontMetrics.ascent
        val baseline = paddingTop + (contentHeight - textHeight) / 2f - fontMetrics.ascent

        val reveal = revealWindow(baseX, fullTextWidth, contentLeft, contentRight) ?: return
        canvas.withSave {
            clipRect(reveal.left, 0f, reveal.right, height.toFloat())
            drawText(lyricText, baseX, baseline, baseFillPaint)
        }
        if (outlinePaint.strokeWidth > 0f || shadowBlurRadiusPx > 0f) {
            drawTextEffectLayer(canvas, reveal, baseX, baseline, contentWidth, edgeMaskProgress)
        }
    }

    private fun measureWrappedText(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val effectPadding = paddingLeft + paddingRight + ceil(outlinePaint.strokeWidth * 2f).toInt()
        val desiredWidth = ceil(lyricTextWidth()).toInt() + effectPadding
        val measuredWidth = resolveSize(desiredWidth, widthMeasureSpec)
        val contentWidth = (measuredWidth - effectPadding).coerceAtLeast(1)
        if (wrappedLayout == null || wrappedContentWidth != contentWidth) {
            wrappedContentWidth = contentWidth
            wrappedLayout = FloatingLyricsWrappedLayout(
                lyricText, contentWidth, baseFillPaint, targetAlignmentFactor, lineSpacingAdjustmentPx
            )
        }
        val desiredHeight = wrappedLayout!!.heightPx + paddingTop + paddingBottom
        setMeasuredDimension(measuredWidth, resolveSize(desiredHeight, heightMeasureSpec))
    }

    private fun drawWrappedText(canvas: Canvas) {
        val layout = wrappedLayout ?: return
        canvas.withSave {
            translate(paddingLeft + outlinePaint.strokeWidth, paddingTop.toFloat())
            layout.clipReveal(this, revealProgress, maxOf(outlinePaint.strokeWidth, shadowBlurRadiusPx))
            layout.draw(this, baseFillPaint)
            if (outlinePaint.strokeWidth > 0f || shadowBlurRadiusPx > 0f) {
                val layer = saveLayer(
                    -paddingLeft.toFloat(), -paddingTop.toFloat(),
                    width.toFloat(), height.toFloat(), null
                )
                layout.draw(this, if (outlinePaint.strokeWidth > 0f) outlinePaint else fillPaint)
                eraseFillPaint.xfermode = eraseFillXfermode
                layout.draw(this, eraseFillPaint)
                eraseFillPaint.xfermode = null
                restoreToCount(layer)
            }
        }
    }

    private fun revealWindow(
        baseX: Float,
        fullTextWidth: Float,
        contentLeft: Float,
        contentRight: Float
    ): LyricRevealWindow? {
        val usesShadow = renderStyle == FLOATING_LYRICS_RENDER_STYLE_SHADOW
        return resolveRevealWindow(
            revealProgress = revealProgress,
            baseX = baseX,
            textWidthPx = fullTextWidth,
            boundLeft = if (usesShadow) 0f else contentLeft,
            boundRight = if (usesShadow) width.toFloat() else contentRight,
            effectExtentPx = if (usesShadow) {
                shadowBlurRadiusPx + abs(shadowOffsetYPx)
            } else {
                outlinePaint.strokeWidth
            }
        )
    }

    private fun drawTextEffectLayer(
        canvas: Canvas,
        reveal: LyricRevealWindow,
        baseX: Float,
        baseline: Float,
        contentWidth: Float,
        edgeMaskProgress: Float
    ) {
        val layerSaveCount = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        canvas.withSave {
            clipRect(reveal.left, 0f, reveal.right, height.toFloat())
            if (outlinePaint.strokeWidth > 0f) {
                drawText(lyricText, baseX, baseline, outlinePaint)
            } else {
                drawText(lyricText, baseX, baseline, fillPaint)
            }
            eraseFillPaint.xfermode = eraseFillXfermode
            drawText(lyricText, baseX, baseline, eraseFillPaint)
            eraseFillPaint.xfermode = null
        }
        if (edgeMaskProgress > 0f) {
            drawEdgeMask(canvas, contentWidth, edgeMaskProgress)
        }
        canvas.restoreToCount(layerSaveCount)
    }

    override fun onDetachedFromWindow() {
        cancelAnimations()
        super.onDetachedFromWindow()
    }

    private fun startRevealAnimation(durationMs: Long? = null) {
        revealAnimator?.cancel()
        stopScroll()
        revealProgress = if (lyricText.isBlank()) 1f else 0f
        invalidate()
        if (lyricText.isBlank()) {
            return
        }
        revealAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            var canceled = false
            duration = durationMs ?: resolveRevealDurationMs(lyricText)
            interpolator = linearInterpolator
            addUpdateListener { animator ->
                revealProgress = animator.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    canceled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!canceled) {
                        revealProgress = 1f
                        restartScrollAfterLayout()
                    }
                }
            })
            start()
        }
    }

    private fun showTextWithoutReveal() {
        revealAnimator?.cancel()
        stopScroll()
        revealProgress = 1f
        invalidate()
        restartScrollAfterLayout()
    }

    private fun restartScrollAfterLayout() {
        stopScroll(resetOffset = true)
        if (wrapLongLines || !playbackActive || revealProgress < 1f || lyricText.isBlank()) {
            return
        }
        invalidate()
        val requestId = scrollStartRequestId
        val expectedText = lyricText
        post {
            if (requestId == scrollStartRequestId && expectedText == lyricText && revealProgress >= 1f) {
                startScrollIfNeeded()
            }
        }
    }

    private fun lyricTextWidth(): Float {
        if (cachedTextWidth.isNaN()) cachedTextWidth = fillPaint.measureText(lyricText)
        return cachedTextWidth
    }

    private fun lyricFontMetrics(): Paint.FontMetrics {
        if (!fontMetricsValid) {
            fillPaint.getFontMetrics(cachedFontMetrics)
            fontMetricsValid = true
        }
        return cachedFontMetrics
    }

    private fun startScrollIfNeeded() {
        if (wrapLongLines || !playbackActive || !screenOn || width <= 0 || lyricText.isBlank()) {
            return
        }
        val contentWidth = (width - paddingLeft - paddingRight - outlinePaint.strokeWidth * 2f)
            .coerceAtLeast(1f)
        val overflow = (lyricTextWidth() - contentWidth).coerceAtLeast(0f)
        if (!shouldStartScroll(
                playbackActive = playbackActive,
                viewWidthPx = width,
                contentWidthPx = contentWidth,
                textWidthPx = lyricTextWidth(),
                thresholdPx = dp(MIN_SCROLL_OVERFLOW_DP).toFloat()
            )
        ) {
            return
        }
        val pxPerSecond = dp(38).coerceAtLeast(1).toFloat()
        val durationMs = ((overflow / pxPerSecond) * 1000f)
            .roundToLong()
            .coerceIn(2200L, 9000L)
        scrollAnimator = ValueAnimator.ofFloat(0f, overflow).apply {
            startDelay = 520L
            duration = durationMs
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = linearInterpolator
            addUpdateListener { animator ->
                scrollOffset = animator.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun cancelAnimations() {
        revealAnimator?.cancel()
        alignmentAnimator?.cancel()
        stopScroll()
        revealAnimator = null
        alignmentAnimator = null
    }

    private fun stopScroll(resetOffset: Boolean = false) {
        scrollStartRequestId += 1
        scrollAnimator?.cancel()
        scrollAnimator = null
        if (resetOffset) {
            scrollOffset = 0f
        }
    }

    private fun drawEdgeMask(
        canvas: Canvas,
        contentWidthPx: Float,
        progress: Float
    ) {
        val normalizedProgress = progress.coerceIn(0f, 1f)
        if (normalizedProgress <= 0f) {
            return
        }
        val fadeWidthPx = resolveEdgeFadeWidthPx(
            contentWidthPx = contentWidthPx,
            density = resources.displayMetrics.density
        )
        val viewWidthPx = width.toFloat()
        if (viewWidthPx <= 0f || fadeWidthPx <= 0f) {
            return
        }
        if (edgeMaskShader == null ||
            edgeMaskWidthPx != viewWidthPx ||
            edgeMaskFadeWidthPx != fadeWidthPx
        ) {
            val edgeFraction = (fadeWidthPx / viewWidthPx).coerceIn(
                0.01f,
                EDGE_FADE_MAX_FRACTION
            )
            edgeMaskShader = LinearGradient(
                0f,
                0f,
                viewWidthPx,
                0f,
                intArrayOf(
                    android.graphics.Color.BLACK,
                    android.graphics.Color.TRANSPARENT,
                    android.graphics.Color.TRANSPARENT,
                    android.graphics.Color.BLACK
                ),
                floatArrayOf(0f, edgeFraction, 1f - edgeFraction, 1f),
                Shader.TileMode.CLAMP
            )
            edgeMaskWidthPx = viewWidthPx
            edgeMaskFadeWidthPx = fadeWidthPx
        }
        edgeMaskPaint.shader = edgeMaskShader
        edgeMaskPaint.xfermode = edgeMaskXfermode
        edgeMaskPaint.alpha = (normalizedProgress * 255f).roundToInt()
        canvas.drawRect(0f, 0f, viewWidthPx, height.toFloat(), edgeMaskPaint)
        edgeMaskPaint.alpha = 255
        edgeMaskPaint.xfermode = null
        edgeMaskPaint.shader = null
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).roundToLong().toInt()
    }

    private data class LyricTextStyle(
        val textColor: Int,
        val effectColor: Int,
        val textSizePx: Float,
        val effectWidthPx: Float,
        val renderStyle: String,
        val bold: Boolean
    )

    internal data class LyricTextEffectMetrics(
        val shadowBlurRadiusPx: Float,
        val shadowOffsetYPx: Float,
        val strokeWidthPx: Float,
        val horizontalPaddingPx: Int,
        val verticalPaddingPx: Int
    )

    internal data class LyricRevealWindow(val left: Float, val right: Float)

    companion object {
        private const val SHORT_REVEAL_CHARACTER_COUNT = 10
        private const val SHORT_REVEAL_DURATION_PER_CHARACTER_MS = 36L
        private const val LONG_REVEAL_DURATION_PER_CHARACTER_MS = 18L
        private const val MIN_REVEAL_DURATION_MS = 360L
        private const val MAX_REVEAL_DURATION_MS = 900L
        private const val SHADOW_OFFSET_RATIO = 0.5f
        private const val MIN_SCROLL_OVERFLOW_DP = 2
        private const val EDGE_MASK_ACTIVATION_DISTANCE_DP = 8
        private const val EDGE_MASK_TRANSITION_DISTANCE_DP = 12
        private const val EDGE_FADE_WIDTH_DP = 24f
        private const val EDGE_FADE_MAX_FRACTION = 0.22f

        fun resolveRevealDurationMs(text: String): Long {
            val characterCount = text.codePointCount(0, text.length)
            val shortCharacterCount = characterCount.coerceAtMost(SHORT_REVEAL_CHARACTER_COUNT)
            val longCharacterCount = characterCount - shortCharacterCount
            return (
                shortCharacterCount.toLong() * SHORT_REVEAL_DURATION_PER_CHARACTER_MS +
                    longCharacterCount.toLong() * LONG_REVEAL_DURATION_PER_CHARACTER_MS
                ).coerceIn(MIN_REVEAL_DURATION_MS, MAX_REVEAL_DURATION_MS)
        }

        internal fun resolveTextEffectMetrics(
            usesOutline: Boolean,
            effectWidthPx: Float,
            onePx: Int
        ): LyricTextEffectMetrics {
            val horizontalPaddingPx = ceil(effectWidthPx + onePx).toInt()
            if (usesOutline) {
                return LyricTextEffectMetrics(
                    shadowBlurRadiusPx = 0f,
                    shadowOffsetYPx = 0f,
                    strokeWidthPx = effectWidthPx,
                    horizontalPaddingPx = horizontalPaddingPx,
                    verticalPaddingPx = ceil(effectWidthPx * 0.5f).toInt()
                )
            }
            val shadowOffsetYPx = effectWidthPx * SHADOW_OFFSET_RATIO
            return LyricTextEffectMetrics(
                shadowBlurRadiusPx = effectWidthPx,
                shadowOffsetYPx = shadowOffsetYPx,
                strokeWidthPx = 0f,
                horizontalPaddingPx = horizontalPaddingPx,
                verticalPaddingPx = ceil(effectWidthPx + abs(shadowOffsetYPx) + onePx).toInt()
            )
        }

        internal fun resolveRevealWindow(
            revealProgress: Float,
            baseX: Float,
            textWidthPx: Float,
            boundLeft: Float,
            boundRight: Float,
            effectExtentPx: Float
        ): LyricRevealWindow? {
            val window = if (revealProgress >= 1f) {
                LyricRevealWindow(boundLeft, boundRight)
            } else {
                LyricRevealWindow(
                    left = (baseX - effectExtentPx).coerceIn(boundLeft, boundRight),
                    right = (baseX + textWidthPx * revealProgress + effectExtentPx)
                        .coerceIn(boundLeft, boundRight)
                )
            }
            return window.takeUnless { it.right <= it.left }
        }

        internal fun shouldStartScroll(
            playbackActive: Boolean,
            viewWidthPx: Int,
            contentWidthPx: Float,
            textWidthPx: Float,
            thresholdPx: Float
        ): Boolean {
            return playbackActive && viewWidthPx > 0 &&
                textWidthPx - contentWidthPx > thresholdPx
        }

        internal fun resolveEdgeMaskProgress(
            scrollOffsetPx: Float,
            overflowPx: Float,
            activationDistancePx: Float,
            transitionDistancePx: Float
        ): Float {
            if (!scrollOffsetPx.isFinite() || !overflowPx.isFinite()) {
                return 0f
            }
            val overflow = overflowPx.coerceAtLeast(0f)
            val activationDistance = activationDistancePx
                .takeIf { it.isFinite() }
                ?.coerceAtLeast(0f)
                ?: return 0f
            val availableFadeDistance = overflow * 0.5f - activationDistance
            if (availableFadeDistance <= 0f) {
                return 0f
            }
            val transitionDistance = transitionDistancePx
                .takeIf { it.isFinite() && it > 0f }
                ?.coerceAtMost(availableFadeDistance)
                ?: return 0f
            val clampedOffset = scrollOffsetPx.coerceIn(0f, overflow)
            val distanceFromEndpoint = minOf(clampedOffset, overflow - clampedOffset)
            val progress = ((distanceFromEndpoint - activationDistance) / transitionDistance)
                .coerceIn(0f, 1f)
            return progress * progress * (3f - 2f * progress)
        }

        internal fun resolveEdgeFadeWidthPx(
            contentWidthPx: Float,
            density: Float
        ): Float {
            val safeDensity = density.takeIf { it.isFinite() && it > 0f } ?: 1f
            return minOf(
                EDGE_FADE_WIDTH_DP * safeDensity,
                contentWidthPx.coerceAtLeast(1f) * EDGE_FADE_MAX_FRACTION
            )
        }
    }
}
