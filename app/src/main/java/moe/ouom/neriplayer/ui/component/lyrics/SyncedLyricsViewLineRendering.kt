package moe.ouom.neriplayer.ui.component.lyrics

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.component/SyncedLyricsView
 * Created: 2025/8/13
 */

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.parser.calculateLineProgress
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.floor
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring

private const val LYRIC_TRANSLATION_GAP_REFERENCE_SP = 16f
private const val LYRIC_TRANSLATION_GAP_REFERENCE_DP = 4f
private const val LYRIC_TRANSLATION_GAP_MIN_DP = 2f
private const val LYRIC_TRANSLATION_GAP_MAX_DP = 8f
private const val EMBEDDED_ACTIVE_LINE_SCALE = 1.025f
private const val EMBEDDED_INACTIVE_LINE_SCALE = 0.985f
internal const val EMBEDDED_LINE_SCALE_DURATION_MS = 220
private const val EMBEDDED_TRANSLATION_ENTER_DURATION_MS = 220
private const val EMBEDDED_TRANSLATION_EXIT_DURATION_MS = 220
private const val EMBEDDED_TRANSLATION_ENTER_SCALE = 0.98f
private const val EMBEDDED_TRANSLATION_EXIT_SCALE = 0.99f
private const val MANUAL_TRANSLATION_ENTER_DURATION_MS = 260
private const val MANUAL_TRANSLATION_EXIT_DURATION_MS = 220
private const val MANUAL_TRANSLATION_ENTER_SCALE = 0.97f
private const val MANUAL_TRANSLATION_EXIT_SCALE = 0.99f
private const val MANUAL_LYRIC_PRESENTATION_DURATION_MS = 280
private const val JAPANESE_LYRIC_TRANSLATION_EXTRA_GAP_DP = 3f
internal const val LYRIC_LINE_HEIGHT_MULTIPLIER = 1.18f
private const val LYRIC_TRANSLATION_LINE_HEIGHT_MULTIPLIER = 1.12f
private val ACTIVE_LYRIC_REVEAL_HORIZONTAL_PADDING = 4.dp

private data class LyricInkMetrics(
    val coverage: Float
)

internal data class LyricRevealClipBounds(
    val left: Float,
    val right: Float
)

internal fun resolveEmbeddedLyricScale(isActive: Boolean): Float {
    return if (isActive) EMBEDDED_ACTIVE_LINE_SCALE else EMBEDDED_INACTIVE_LINE_SCALE
}

internal fun resolveEmbeddedLyricHorizontalOverflowPadding(
    maxTextWidth: Dp,
    maxLineScale: Float
): Dp {
    val width = maxTextWidth.value
    if (!width.isFinite() || width <= 0f || !maxLineScale.isFinite() || maxLineScale <= 1f) {
        return 0.dp
    }
    return (width * (maxLineScale - 1f) / 2f).dp
}

internal fun resolveActiveLyricRevealHorizontalPadding(): Dp {
    return ACTIVE_LYRIC_REVEAL_HORIZONTAL_PADDING
}

private fun Float.positiveFiniteOrNull(): Float? = takeIf { it.isFinite() && it > 0f }

internal fun resolveLyricRevealClipBounds(
    lineLeft: Float,
    lineRight: Float,
    horizontalBleedPx: Float,
    containerWidth: Float
): LyricRevealClipBounds {
    val safeContainerWidth = containerWidth.positiveFiniteOrNull()
        ?: lineRight.coerceAtLeast(lineLeft)
    val safeBleed = horizontalBleedPx.positiveFiniteOrNull() ?: 0f
    val safeLeft = lineLeft.coerceIn(0f, safeContainerWidth)
    val safeRight = lineRight.coerceIn(safeLeft, safeContainerWidth)
    return LyricRevealClipBounds(
        left = (safeLeft - safeBleed).coerceAtLeast(0f),
        right = (safeRight + safeBleed).coerceAtMost(safeContainerWidth)
    )
}

internal fun resolveEmbeddedTranslationTransformOrigin(): TransformOrigin {
    return TransformOrigin(pivotFractionX = 0.5f, pivotFractionY = 0.35f)
}

internal fun resolveLyricClearPresentationTarget(
    isManualPresentation: Boolean
): Float {
    return if (isManualPresentation) 1f else 0f
}

@Composable
internal fun rememberLyricClearPresentationProgress(
    isManualPresentation: Boolean
): Float {
    // new lazy items begin in playback form so they do not pop clear mid-gesture
    val presentationProgress = remember { Animatable(0f) }

    LaunchedEffect(isManualPresentation) {
        presentationProgress.animateTo(
            targetValue = resolveLyricClearPresentationTarget(isManualPresentation),
            animationSpec = tween(
                durationMillis = MANUAL_LYRIC_PRESENTATION_DURATION_MS,
                easing = FastOutSlowInEasing
            )
        )
    }

    return presentationProgress.value
}

private fun lyricTranslationEnterTransition(
    transitionMode: LyricTranslationTransitionMode
): EnterTransition {
    val isManualExpansion = transitionMode == LyricTranslationTransitionMode.MANUAL_EXPANSION
    val enterDuration = if (isManualExpansion) {
        MANUAL_TRANSLATION_ENTER_DURATION_MS
    } else {
        EMBEDDED_TRANSLATION_ENTER_DURATION_MS
    }
    val enterScale = if (isManualExpansion) {
        MANUAL_TRANSLATION_ENTER_SCALE
    } else {
        EMBEDDED_TRANSLATION_ENTER_SCALE
    }
    return fadeIn(
        animationSpec = tween(
            durationMillis = enterDuration,
            easing = FastOutSlowInEasing
        )
    ) + scaleIn(
        initialScale = enterScale,
        transformOrigin = resolveEmbeddedTranslationTransformOrigin(),
        animationSpec = tween(
            durationMillis = enterDuration,
            easing = FastOutSlowInEasing
        )
    ) + expandVertically(
        expandFrom = Alignment.Top,
        animationSpec = tween(
            durationMillis = enterDuration,
            easing = FastOutSlowInEasing
        )
    )
}

private fun lyricTranslationExitTransition(
    transitionMode: LyricTranslationTransitionMode
): ExitTransition {
    val isManualExpansion = transitionMode == LyricTranslationTransitionMode.MANUAL_EXPANSION
    val exitDuration = if (isManualExpansion) {
        MANUAL_TRANSLATION_EXIT_DURATION_MS
    } else {
        EMBEDDED_TRANSLATION_EXIT_DURATION_MS
    }
    val exitScale = if (isManualExpansion) {
        MANUAL_TRANSLATION_EXIT_SCALE
    } else {
        EMBEDDED_TRANSLATION_EXIT_SCALE
    }
    return fadeOut(
        animationSpec = tween(
            durationMillis = exitDuration,
            easing = FastOutSlowInEasing
        )
    ) + scaleOut(
        targetScale = exitScale,
        transformOrigin = resolveEmbeddedTranslationTransformOrigin(),
        animationSpec = tween(
            durationMillis = exitDuration,
            easing = FastOutSlowInEasing
        )
    ) + shrinkVertically(
        shrinkTowards = Alignment.Top,
        animationSpec = tween(
            durationMillis = exitDuration,
            easing = FastOutSlowInEasing
        )
    )
}

internal fun interpolateLyricVisualValue(
    playbackValue: Float,
    clearValue: Float,
    clearPresentationProgress: Float
): Float {
    return playbackValue + (clearValue - playbackValue) * clearPresentationProgress
}

private val JAPANESE_KANA_RANGES = arrayOf(
    '\u3040'..'\u30FF',
    '\u31F0'..'\u31FF',
    '\uFF66'..'\uFF9F'
)

private fun isJapaneseKana(char: Char): Boolean {
    return JAPANESE_KANA_RANGES.any { range -> char in range }
}

internal fun containsJapaneseKana(text: String): Boolean {
    return text.any(::isJapaneseKana)
}

internal fun resolveLyricTranslationExtraGap(
    lyricText: String,
    isLyricsPage: Boolean
): Dp {
    return if (isLyricsPage && containsJapaneseKana(lyricText)) {
        JAPANESE_LYRIC_TRANSLATION_EXTRA_GAP_DP.dp
    } else {
        0.dp
    }
}

internal fun resolveLyricTranslationGap(
    lyricFontSize: TextUnit,
    translationFontSize: TextUnit,
    lyricGlyphCoverage: Float = 1f,
    translationGlyphCoverage: Float = 1f,
    fontScale: Float = 1f
): Dp {
    val lyricSize = lyricFontSize.value.positiveFiniteOrNull()
    val translationSize = translationFontSize.value.positiveFiniteOrNull()
    val referenceFontSize = when {
        lyricSize != null && translationSize != null -> (lyricSize + translationSize) / 2f
        lyricSize != null -> lyricSize
        translationSize != null -> translationSize
        else -> LYRIC_TRANSLATION_GAP_REFERENCE_SP
    }
    val glyphCoverage = (
        lyricGlyphCoverage.coerceAtLeast(0f) + translationGlyphCoverage.coerceAtLeast(0f)
        ) / 2f
    val scaledGap = referenceFontSize /
        LYRIC_TRANSLATION_GAP_REFERENCE_SP * LYRIC_TRANSLATION_GAP_REFERENCE_DP *
        glyphCoverage.coerceIn(0.75f, 1f) * fontScale.coerceAtLeast(0.1f)
    return scaledGap.coerceIn(
        LYRIC_TRANSLATION_GAP_MIN_DP,
        LYRIC_TRANSLATION_GAP_MAX_DP
    ).dp
}

private fun measureLyricInkMetrics(
    text: String,
    fontSize: TextUnit,
    typeface: Typeface
): LyricInkMetrics {
    val sizeSp = fontSize.value.positiveFiniteOrNull() ?: LYRIC_TRANSLATION_GAP_REFERENCE_SP
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sizeSp
        this.typeface = typeface
    }
    val bounds = Rect()
    val glyphHeight = text.lineSequence()
        .filter { it.isNotEmpty() }
        .maxOfOrNull { line ->
            paint.getTextBounds(line, 0, line.length, bounds)
            bounds.height().toFloat()
        }
        ?: 0f
    return LyricInkMetrics(
        coverage = (glyphHeight / sizeSp).coerceIn(0f, 1.5f)
    )
}

private fun resolveLyricFontTypeface(fontWeight: FontWeight): Typeface {
    return if (fontWeight >= FontWeight.Medium) {
        Typeface.create("sans-serif-medium", Typeface.NORMAL)
    } else {
        Typeface.create("sans-serif", Typeface.NORMAL)
    }
}

internal fun resolveLyricLineHeight(fontSize: TextUnit, multiplier: Float): TextUnit {
    return if (fontSize.value.positiveFiniteOrNull() != null) {
        fontSize * multiplier
    } else {
        (LYRIC_TRANSLATION_GAP_REFERENCE_SP * multiplier).sp
    }
}

@Stable
data class LyricVisualSpec(
    val pageTiltDeg: Float = 9f,
    val activeScale: Float = 1.1f,
    val nearScale: Float = 0.9f,
    val farScale: Float = 0.88f,

    val farScaleMin: Float = 0.8f,
    val farScaleFalloffPerStep: Float = 0.02f,

    val inactiveBlurNear: Dp = 2.dp,
    val inactiveBlurFar: Dp = 3.dp,
    val flipDurationMs: Int = 260
)

@Composable
internal fun animateFloatWhenEnabled(
    targetValue: Float,
    enabled: Boolean,
    animationDurationMs: Int? = null,
    label: String
): State<Float> {
    val animationSpec = if (animationDurationMs != null) {
        tween<Float>(durationMillis = animationDurationMs)
    } else {
        spring(
            stiffness = Spring.StiffnessLow,
            dampingRatio = 0.85f
        )
    }
    val animated = animateFloatAsState(
        targetValue = targetValue,
        animationSpec = animationSpec,
        label = label
    )
    val immediate = rememberUpdatedState(targetValue)
    return if (enabled) animated else immediate
}

@Composable
internal fun AnimatedLyricTranslation(
    text: String,
    visible: Boolean,
    transitionMode: LyricTranslationTransitionMode,
    textColor: Color,
    lyricText: String,
    lyricFontSize: TextUnit,
    fontSize: TextUnit,
    isLyricsPage: Boolean
) {
    val initiallyVisible =
        visible && transitionMode == LyricTranslationTransitionMode.PLAYBACK_CHANGE
    val visibilityState = remember { MutableTransitionState(initiallyVisible) }
    visibilityState.targetState = visible

    AnimatedVisibility(
        visibleState = visibilityState,
        enter = lyricTranslationEnterTransition(transitionMode),
        exit = lyricTranslationExitTransition(transitionMode)
    ) {
        LyricTranslationText(
            text = text,
            textColor = textColor,
            lyricText = lyricText,
            lyricFontSize = lyricFontSize,
            fontSize = fontSize,
            isLyricsPage = isLyricsPage
        )
    }
}

@Composable
private fun LyricTranslationText(
    text: String,
    textColor: Color,
    lyricText: String,
    lyricFontSize: TextUnit,
    fontSize: TextUnit,
    isLyricsPage: Boolean
) {
    val density = LocalDensity.current
    val translationGap = remember(
        lyricText,
        text,
        lyricFontSize,
        fontSize,
        isLyricsPage,
        density.fontScale
    ) {
        val lyricMetrics = measureLyricInkMetrics(
            text = lyricText,
            fontSize = lyricFontSize,
            typeface = resolveLyricFontTypeface(FontWeight.Medium)
        )
        val translationMetrics = measureLyricInkMetrics(
            text = text,
            fontSize = fontSize,
            typeface = resolveLyricFontTypeface(FontWeight.Normal)
        )
        resolveLyricTranslationGap(
            lyricFontSize = lyricFontSize,
            translationFontSize = fontSize,
            lyricGlyphCoverage = lyricMetrics.coverage,
            translationGlyphCoverage = translationMetrics.coverage,
            fontScale = density.fontScale
        ) + resolveLyricTranslationExtraGap(
            lyricText = lyricText,
            isLyricsPage = isLyricsPage
        )
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(translationGap))
        Text(
            text = text,
            style = TextStyle(
                color = textColor.copy(alpha = 0.85f),
                fontSize = fontSize,
                fontWeight = FontWeight.Normal,
                textAlign = TextAlign.Center,
                lineHeight = resolveLyricLineHeight(
                    fontSize,
                    spacedLyricLineHeight(
                        LYRIC_TRANSLATION_LINE_HEIGHT_MULTIPLIER, LocalLyricLineSpacingScale.current
                    )
                )
            ),
            maxLines = Int.MAX_VALUE,
            softWrap = true
        )
    }
}


/**
 * 解析网易云 yrc (逐字/逐词)
 * 示例: [12580,3470](12580,250,0)难(12830,300,0)以
 * 会把每段文字的长度写入 WordTiming.charCount, 用于多行逐字揭示
 */
/** 小数字符偏移的多行 reveal */
internal fun Modifier.multilineGradientReveal(
    layout: TextLayoutResult?,
    revealOffsetChars: Float?,
    textLength: Int,
    fadeWidth: Dp,
    line: LyricEntry? = null,
    interpolatedPositionState: InterpolatedPlaybackPositionState? = null,
    lyricOffsetMs: Long = 0L,
    horizontalContentInset: Dp = 0.dp,
    parallelParagraphs: List<TextRange> = emptyList()
): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        if (layout == null || textLength == 0) {
            drawContent()
            return@drawWithContent
        }
        val effectiveRevealOffsetChars = resolveDrawTimeRevealOffsetChars(
            revealOffsetChars = revealOffsetChars,
            line = line,
            interpolatedPositionState = interpolatedPositionState,
            lyricOffsetMs = lyricOffsetMs
        )
        // 进度达100%, 直接显示全部高亮, 跳过裁剪
        if (effectiveRevealOffsetChars == null || effectiveRevealOffsetChars >= textLength) {
            drawContent()
            return@drawWithContent
        }
        drawRevealedLines(
            layout = layout,
            revealedChars = effectiveRevealOffsetChars.coerceIn(0f, textLength.toFloat()),
            horizontalInsetPx = horizontalContentInset.toPx(),
            fadePx = fadeWidth.toPx(),
            parallelParagraphs = parallelParagraphs
        )
    }

/** 未提供字符偏移时, 在绘制阶段按插值播放位置计算, 返回 null 表示直接绘制原文 */
internal fun resolveDrawTimeRevealOffsetChars(
    revealOffsetChars: Float?,
    line: LyricEntry?,
    interpolatedPositionState: InterpolatedPlaybackPositionState?,
    lyricOffsetMs: Long
): Float? {
    if (revealOffsetChars != null) return revealOffsetChars
    if (line == null || interpolatedPositionState == null) return null
    val drawTimeMs = (interpolatedPositionState.renderedPositionMs + lyricOffsetMs).coerceAtLeast(0L)
    return line.text.length * calculateLineProgress(line, drawTimeMs).coerceIn(0f, 1f)
}

// 遍历所有行, 分三种情况处理, 已完成行, 当前行, 未开始行
private fun ContentDrawScope.drawRevealedLines(
    layout: TextLayoutResult,
    revealedChars: Float,
    horizontalInsetPx: Float,
    fadePx: Float,
    parallelParagraphs: List<TextRange>
) {
    var paragraphIndex = 0
    val progress = revealedChars / layout.layoutInput.text.length
    for (lineIndex in 0 until layout.lineCount) {
        val lineStartIdx = layout.getLineStart(lineIndex) // 该行第一个字符的索引
        val lineEndIdx = layout.getLineEnd(lineIndex, true) // 该行最后一个字符的索引 (含换行符)
        while (paragraphIndex < parallelParagraphs.lastIndex &&
            lineStartIdx > parallelParagraphs[paragraphIndex].end
        ) {
            paragraphIndex++
        }
        val paragraph = parallelParagraphs.getOrNull(paragraphIndex)
        val rowRevealedChars = paragraph?.let { it.start + it.length * progress } ?: revealedChars
        if (rowRevealedChars >= lineEndIdx) {
            // 进度超过该行最后一个字符, 直接绘制全高亮
            val lineClipBounds = layout.revealClipBounds(lineIndex, horizontalInsetPx, size.width)
            clipRect(
                left = lineClipBounds.left,
                top = layout.getLineTop(lineIndex),
                right = lineClipBounds.right,
                bottom = layout.getLineBottom(lineIndex)
            ) {
                this@drawRevealedLines.drawContent()
            }
        } else if (rowRevealedChars >= lineStartIdx) {
            // 进度落在该行内, 执行渐变裁剪; 进度未到的行不绘制高亮
            drawPartiallyRevealedLine(layout, lineIndex, rowRevealedChars, horizontalInsetPx, fadePx)
        }
    }
}

private fun TextLayoutResult.revealClipBounds(
    lineIndex: Int,
    horizontalInsetPx: Float,
    containerWidth: Float
): LyricRevealClipBounds {
    return resolveLyricRevealClipBounds(
        lineLeft = getLineLeft(lineIndex) + horizontalInsetPx,
        lineRight = getLineRight(lineIndex) + horizontalInsetPx,
        horizontalBleedPx = horizontalInsetPx,
        containerWidth = containerWidth
    )
}

// 使用 getBoundingBox 获取更准确的字符边界, 避免字体渲染偏移
private fun TextLayoutResult.revealCharLeft(charIndex: Int, horizontalInsetPx: Float): Float {
    return try {
        getBoundingBox(charIndex).left + horizontalInsetPx
    } catch (e: Exception) {
        getHorizontalPosition(charIndex, usePrimaryDirection = true) + horizontalInsetPx
    }
}

private fun ContentDrawScope.drawPartiallyRevealedLine(
    layout: TextLayoutResult,
    lineIndex: Int,
    revealedChars: Float,
    horizontalInsetPx: Float,
    fadePx: Float
) {
    val lineStartIdx = layout.getLineStart(lineIndex)
    val lineEndIdx = layout.getLineEnd(lineIndex, true)
    val lineClipBounds = layout.revealClipBounds(lineIndex, horizontalInsetPx, size.width)
    val currentIdxInLine = (revealedChars - lineStartIdx).coerceAtLeast(0f)
    val currentCharIdx = lineStartIdx + floor(currentIdxInLine).toInt()
    val frac = (currentIdxInLine - floor(currentIdxInLine)).coerceIn(0f, 1f)

    // 计算当前字符和下一个字符的X坐标
    val x0 = layout.revealCharLeft(currentCharIdx, horizontalInsetPx)
    val x1 = if (currentCharIdx >= lineEndIdx - 1) {
        layout.getLineRight(lineIndex) + horizontalInsetPx // 该行最后一个字符，X1取行右边界
    } else {
        layout.revealCharLeft(currentCharIdx + 1, horizontalInsetPx)
    }

    // 确保X坐标在当前行范围内
    val lineLeft = lineClipBounds.left
    val lineRight = lineClipBounds.right
    val lineTop = layout.getLineTop(lineIndex)
    val lineBottom = layout.getLineBottom(lineIndex)
    val x = (x0 + (x1 - x0) * frac).coerceIn(lineLeft, lineRight)

    if (fadePx <= 0.5f) {
        clipRect(left = lineLeft, top = lineTop, right = x, bottom = lineBottom) {
            this@drawPartiallyRevealedLine.drawContent()
        }
        return
    }
    // 计算渐变范围
    val start = (x - fadePx).coerceAtLeast(lineLeft)

    // 裁剪并绘制当前行的渐变高亮
    clipRect(left = lineLeft, top = lineTop, right = lineRight, bottom = lineBottom) {
        this@drawPartiallyRevealedLine.drawContent()

        // 绘制渐变遮罩
        val lineWidth = (lineRight - lineLeft).coerceAtLeast(1f)
        val s1 = ((start - lineLeft) / lineWidth).coerceIn(0f, 1f)
        val s2 = ((x - lineLeft) / lineWidth).coerceIn(0f, 1f)
        val leftStop = minOf(s1, s2)
        val rightStop = maxOf(s1, s2)
        val brush = Brush.horizontalGradient(
            colorStops = arrayOf(
                0f to Color.White,
                leftStop to Color.White,
                rightStop to Color.Transparent,
                1f to Color.Transparent
            ),
            startX = lineLeft,
            endX = lineRight
        )
        drawRect(
            brush = brush,
            topLeft = Offset(lineLeft, lineTop),
            size = androidx.compose.ui.geometry.Size(lineRight - lineLeft, lineBottom - lineTop),
            blendMode = BlendMode.DstIn
        )
    }
}

/**
 * 顶层当前行
 */
@Composable
fun SyncedLyricsActiveLine(
    line: LyricEntry,
    currentTimeMs: Long,
    activeColor: Color,
    inactiveColor: Color,
    fontSize: TextUnit,
    fadeWidth: Dp = 12.dp,
    lyricOffsetMs: Long = 0L,
    isPlaying: Boolean = false,
    playbackSpeed: Float = 1f,
    interpolatePlaybackPosition: Boolean = false,
    animateProgress: Boolean = true,
    parallelParagraphReveal: Boolean = true
) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val isLayoutReady by remember { derivedStateOf { layout != null } }
    val interpolatedPositionState = rememberInterpolatedPlaybackPositionState(
        currentTimeMs = currentTimeMs,
        isPlaying = isPlaying && interpolatePlaybackPosition,
        playbackSpeed = playbackSpeed
    )
    val targetLyricTimeMs = (currentTimeMs + lyricOffsetMs).coerceAtLeast(0L)
    val smoothedLyricTimeMs = if (animateProgress) {
        rememberSmoothedLyricTimeMs(targetLyricTimeMs)
    } else {
        targetLyricTimeMs
    }

    // 计算当前行进度
    val progressTarget = remember(line, smoothedLyricTimeMs) {
        calculateLineProgress(line, smoothedLyricTimeMs).coerceIn(0f, 1f)
    }

    val revealOffsetCharsAnimatable = remember(line.text) { Animatable(0f) }
    LaunchedEffect(isLayoutReady, progressTarget, animateProgress) {
        if (!isLayoutReady) return@LaunchedEffect
        if (!animateProgress) return@LaunchedEffect
        val targetChars = line.text.length * progressTarget
        revealOffsetCharsAnimatable.snapTo(targetChars)
    }
    val revealOffsetChars = if (animateProgress) {
        revealOffsetCharsAnimatable.value
    } else if (interpolatePlaybackPosition) {
        null
    } else {
        line.text.length * progressTarget
    }

    val textStyle = TextStyle(
        fontSize = fontSize,
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
        letterSpacing = 0.sp,  // 禁用字符间距调整，确保测量和渲染一致
        lineHeight = resolveLyricLineHeight(
            fontSize, spacedLyricLineHeight(LYRIC_LINE_HEIGHT_MULTIPLIER, LocalLyricLineSpacingScale.current)
        )
    )

    val effectiveFadeWidth = if (line.words.isNullOrEmpty()) fadeWidth else 0.dp
    val revealHorizontalPadding = resolveActiveLyricRevealHorizontalPadding()
    val parallelParagraphs = remember(line.text, line.words.isNullOrEmpty(), parallelParagraphReveal) {
        if (parallelParagraphReveal && line.words.isNullOrEmpty() && '\n' in line.text) {
            // 显式换行的歌词段共享进度，段内的软换行仍按字符顺序推进
            buildList {
                var paragraphStart = 0
                line.text.forEachIndexed { index, char ->
                    if (char == '\n') {
                        add(TextRange(paragraphStart, index))
                        paragraphStart = index + 1
                    }
                }
                add(TextRange(paragraphStart, line.text.length))
            }
        } else {
            emptyList()
        }
    }

    Box {
        // 底版文本
        Text(
            text = line.text,
            modifier = Modifier.padding(horizontal = revealHorizontalPadding),
            style = textStyle.copy(color = inactiveColor),
            maxLines = Int.MAX_VALUE,
            softWrap = true,
            onTextLayout = { newLayout ->
                // 仅在布局实际变化时更新, 减少重绘
                if (layout?.layoutInput != newLayout.layoutInput) {
                    layout = newLayout
                }
            }
        )

        // 高亮文本 - 仅在布局准备好后渲染, 避免旧数据导致的异常
        if (isLayoutReady) {
            Text(
                text = line.text,
                style = textStyle.copy(color = activeColor),
                maxLines = Int.MAX_VALUE,
                softWrap = true,
                modifier = Modifier
                    .multilineGradientReveal(
                        layout = layout,
                        revealOffsetChars = revealOffsetChars,
                        textLength = line.text.length,
                        fadeWidth = effectiveFadeWidth,
                        line = line,
                        interpolatedPositionState = if (interpolatePlaybackPosition) {
                            interpolatedPositionState
                        } else {
                            null
                        },
                        lyricOffsetMs = lyricOffsetMs,
                        horizontalContentInset = revealHorizontalPadding,
                        parallelParagraphs = parallelParagraphs
                    )
                    .padding(horizontal = revealHorizontalPadding)
            )
        }
    }
}

internal data class HeadGlowTarget(
    val x: Float,
    val y: Float
)

internal fun resolveHeadGlowTarget(
    currentLine: Int,
    nextLine: Int,
    currentLineRight: Float,
    currentLineCenterY: Float,
    nextCharLeft: Float,
    nextLineCenterY: Float
): HeadGlowTarget {
    return if (nextLine != currentLine) {
        // 换行时先留在当前行末, 避免最后一个字提前跳到下一行
        HeadGlowTarget(
            x = currentLineRight,
            y = currentLineCenterY
        )
    } else {
        HeadGlowTarget(
            x = nextCharLeft,
            y = nextLineCenterY
        )
    }
}

/**
 * 解析 LRC (逐句)
 * 支持 [mm:ss.SSS] 或 [mm:ss]
 * 没有逐字信息时, 逐字揭示会按整句线性推进
 */
@Composable
fun DebugActiveLine(
    line: LyricEntry,
    currentTimeMs: Long,
    activeColor: Color,
    inactiveColor: Color,
    fontSize: TextUnit
) {
    val progressTarget = remember(line, currentTimeMs) {
        calculateLineProgress(line, currentTimeMs)
    }

    val revealCharIndex = (line.text.length * progressTarget).toInt()

    val highlightedText = line.text.substring(0, revealCharIndex.coerceIn(0, line.text.length))
    val remainingText = line.text.substring(revealCharIndex.coerceIn(0, line.text.length))

    val textStyle = TextStyle(
        fontSize = fontSize,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center
    )

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row {
            Text(
                text = highlightedText,
                style = textStyle,
                color = activeColor,
            )
            Text(
                text = remainingText,
                style = textStyle,
                color = inactiveColor,
            )
        }

        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "Time: $currentTimeMs ms | Progress: ${(progressTarget * 100).toInt()}% | Chars: $revealCharIndex/${line.text.length}",
            fontSize = 12.sp,
            color = Color.Gray,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

internal fun scaleForDistance(d: Int, spec: LyricVisualSpec): Float =
    when {
        d <= 0 -> spec.activeScale
        d == 1 -> spec.nearScale
        else -> (spec.farScale - (d - 2) * spec.farScaleFalloffPerStep)
            .coerceIn(spec.farScaleMin, spec.farScale)
    }

internal fun alphaForDistance(d: Int, near: Float, far: Float): Float =
    when (d) {
        1 -> near
        2 -> far
        else -> (far - 0.08f * (d - 2)).coerceIn(0.16f, far)
    }

internal fun blurForDistance(d: Int, maxBlur: Float): Float =
    when (d) {
        1 -> maxBlur * 1.0f
        2 -> maxBlur * 1.5f
        3 -> maxBlur * 2.0f
        4 -> maxBlur * 2.5f
        else -> maxBlur * 4.0f
    }
