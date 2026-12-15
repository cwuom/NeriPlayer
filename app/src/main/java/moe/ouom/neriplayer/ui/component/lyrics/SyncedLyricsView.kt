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
import moe.ouom.neriplayer.lyrics.parser.findCurrentLineIndex
import moe.ouom.neriplayer.lyrics.parser.matchTranslationsToLineIndices
import moe.ouom.neriplayer.lyrics.parser.prepareBilingualLyricDisplay
import moe.ouom.neriplayer.lyrics.parser.BilingualLyricDisplay
import android.annotation.SuppressLint
import android.os.Build
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToLong
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameNanos
import moe.ouom.neriplayer.ui.animation.AMBIENT_ANIMATION_FRAME_INTERVAL_NANOS
import moe.ouom.neriplayer.ui.animation.isNewAmbientFrameSlot

private const val LYRIC_TIME_SMOOTHING_DURATION_MS = 96
private const val LYRIC_TIME_SMOOTHING_MAX_DELTA_MS = 180L

internal fun shouldAnimateLyricItemPlacement(): Boolean {
    return false
}

internal enum class LyricTranslationTransitionMode {
    MANUAL_EXPANSION,
    PLAYBACK_CHANGE
}

internal fun resolveLyricTranslationTransitionMode(
    isManualReveal: Boolean
): LyricTranslationTransitionMode {
    return if (isManualReveal) {
        LyricTranslationTransitionMode.MANUAL_EXPANSION
    } else {
        LyricTranslationTransitionMode.PLAYBACK_CHANGE
    }
}

internal fun shouldHoldLyricViewportForManualScroll(
    manualScrollAnchorIndex: Int?,
    currentIndex: Int
): Boolean {
    return manualScrollAnchorIndex != null && manualScrollAnchorIndex == currentIndex
}

internal fun resolveInitialLyricScrollIndex(
    currentIndex: Int,
    lyricsSize: Int,
    stabilizeViewport: Boolean
): Int {
    if (!stabilizeViewport || lyricsSize <= 0) return 0
    return currentIndex.coerceIn(0, lyricsSize - 1)
}

internal fun shouldAutoScrollLyricViewport(
    currentIndex: Int,
    lyricsSize: Int,
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    isUserInteracting: Boolean,
    manualScrollAnchorIndex: Int? = null
): Boolean {
    return !isUserInteracting &&
        !shouldHoldLyricViewportForManualScroll(manualScrollAnchorIndex, currentIndex) &&
        currentIndex in 0 until lyricsSize &&
        (firstVisibleItemIndex != currentIndex || firstVisibleItemScrollOffset != 0)
}

internal data class LyricAutoScrollTarget(
    val lineIndex: Int,
    val lyricsSize: Int
)

internal fun shouldFinishLyricAutoScroll(
    requestTarget: LyricAutoScrollTarget,
    latestTarget: LyricAutoScrollTarget
): Boolean = requestTarget == latestTarget

internal fun resolveLyricScrollSessionKey(
    playbackSessionKey: String?,
    lyrics: List<LyricEntry>
): Any {
    return playbackSessionKey?.takeIf { it.isNotBlank() } ?: lyrics
}

internal fun shouldSnapLyricTimeSmoothing(
    displayedTimeMs: Long,
    targetTimeMs: Long,
    maxAnimatedDeltaMs: Long = LYRIC_TIME_SMOOTHING_MAX_DELTA_MS
): Boolean {
    val delta = targetTimeMs - displayedTimeMs
    return delta < 0L || delta > maxAnimatedDeltaMs
}

internal fun resolveLyricSeekPosition(positionMs: Long, durationMs: Long): Long? {
    val safePositionMs = positionMs.coerceAtLeast(0L)
    val safeDurationMs = durationMs.takeIf { it > 0L } ?: return safePositionMs
    return safePositionMs.takeIf { it < safeDurationMs }
}

internal fun resolveLyricTranslationText(
    line: LyricEntry,
    matchedTranslation: LyricEntry?,
    showEmbeddedTranslations: Boolean
): String? {
    return matchedTranslation?.text?.takeIf { it.isNotBlank() }
        ?: line.translation?.takeIf { showEmbeddedTranslations }
}

/**
 * 线性过渡到新的歌词时间；按播放页共用的帧格推进，
 * 不跟随 120 Hz 屏逐帧刷新，否则歌词会单独把整个窗口拉到满帧
 */
@Composable
internal fun rememberSmoothedLyricTimeMs(
    targetTimeMs: Long
): Long {
    var displayedTimeMs by remember { mutableLongStateOf(targetTimeMs) }

    LaunchedEffect(targetTimeMs) {
        val startTimeMs = displayedTimeMs
        if (shouldSnapLyricTimeSmoothing(startTimeMs, targetTimeMs)) {
            displayedTimeMs = targetTimeMs
            return@LaunchedEffect
        }
        val durationNanos = LYRIC_TIME_SMOOTHING_DURATION_MS * 1_000_000L
        var startFrameNanos = 0L
        var lastRenderedFrameNanos = 0L
        while (displayedTimeMs != targetTimeMs) {
            withFrameNanos { frameNanos ->
                if (startFrameNanos == 0L) startFrameNanos = frameNanos
                if (!isNewAmbientFrameSlot(lastRenderedFrameNanos, frameNanos, AMBIENT_ANIMATION_FRAME_INTERVAL_NANOS)) {
                    return@withFrameNanos
                }
                lastRenderedFrameNanos = frameNanos
                val fraction = ((frameNanos - startFrameNanos).toDouble() / durationNanos).coerceIn(0.0, 1.0)
                displayedTimeMs = startTimeMs + ((targetTimeMs - startTimeMs) * fraction).roundToLong()
            }
        }
    }

    return displayedTimeMs
}

/** 上下渐隐 */
fun Modifier.verticalEdgeFade(fadeHeight: Dp): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithCache {
        // 遮罩只随尺寸变化，滚动和逐帧重绘时复用同一个渐变
        val edge = (fadeHeight.toPx() / size.height).coerceIn(0f, 0.44f)
        val brush = if (edge > 0f) verticalEdgeFadeBrush(edge) else null
        onDrawWithContent {
            drawContent()
            if (brush != null) drawRect(brush = brush, size = size, blendMode = BlendMode.DstIn)
        }
    }

internal fun verticalEdgeFadeBrush(edge: Float): Brush {
    val transparentMask = Color.Black.copy(alpha = 0f)
    val lightMask = Color.Black.copy(alpha = 0.12f)
    val mediumMask = Color.Black.copy(alpha = 0.58f)
    val nearOpaqueMask = Color.Black.copy(alpha = 0.9f)
    return Brush.verticalGradient(
        colorStops = arrayOf(
            0.0f to transparentMask,
            edge * 0.3f to lightMask,
            edge * 0.65f to mediumMask,
            edge to nearOpaqueMask,
            edge * 1.12f to Color.Black,
            1f - edge * 1.12f to Color.Black,
            1f - edge to nearOpaqueMask,
            1f - edge * 0.65f to mediumMask,
            1f - edge * 0.3f to lightMask,
            1.0f to transparentMask
        )
    )
}

/** 当前行索引只在跨行时变化，读取它的作用域不会随每个播放位置 tick 失效 */
@Composable
private fun rememberCurrentLyricLineIndex(lines: List<LyricEntry>, timeMs: State<Long>, offsetMs: Long): State<Int> =
    remember(lines, offsetMs) {
        derivedStateOf { findCurrentLineIndex(lines, (timeMs.value + offsetMs).coerceAtLeast(0L)) }
    }

internal fun resolveLyricEdgeFadeHeight(isEmbedded: Boolean): Dp {
    return if (isEmbedded) 56.dp else 72.dp
}

@OptIn(ExperimentalFoundationApi::class)
@SuppressLint("UnusedBoxWithConstraintsScope")
@Composable
fun SyncedLyricsView(
    lyrics: List<LyricEntry>,
    currentTimeMs: Long,
    modifier: Modifier = Modifier,
    textColor: Color = if (isSystemInDarkTheme()) Color.White else Color.Black,
    inactiveAlphaNear: Float = 0.4f,
    inactiveAlphaFar: Float = 0.35f,
    blurInactiveAlphaNear: Float = 0.72f,
    blurInactiveAlphaFar: Float = 0.40f,
    fontSize: TextUnit = 18.sp,
    centerPadding: Dp = 16.dp,
    visualSpec: LyricVisualSpec = LyricVisualSpec(),
    lyricOffsetMs: Long = 0L,
    lyricBlurEnabled: Boolean = true,
    lyricBlurAmount: Float = 10f,
    onLyricClick: ((LyricEntry) -> Unit)? = null,
    onLyricLongClick: ((LyricEntry) -> Unit)? = null,
    translatedLyrics: List<LyricEntry>? = null,
    translationFontSize: TextUnit = 14.sp,
    isPlaying: Boolean = false,
    playbackSpeed: Float = 1f,
    interpolatePlaybackPosition: Boolean = false,
    visualEffectsEnabled: Boolean = true,
    smoothActiveLineProgress: Boolean = true,
    edgeFadeHeight: Dp = resolveLyricEdgeFadeHeight(isEmbedded = false),
    showEmbeddedTranslations: Boolean = true,
    playbackSessionKey: String? = null,
    stableEmbeddedViewport: Boolean = false,
    bilingualDisplayEnabled: Boolean = true
) {
    val translationMatchesByIndex = remember(lyrics, translatedLyrics) {
        matchTranslationsToLineIndices(
            lines = lyrics,
            translations = translatedLyrics.orEmpty().filter { it.text.isNotBlank() }
        )
    }
    val display = remember(lyrics, translationMatchesByIndex, showEmbeddedTranslations, bilingualDisplayEnabled) {
        val translatedLines = lyrics.mapIndexed { index, line ->
            val translation = resolveLyricTranslationText(
                line = line,
                matchedTranslation = translationMatchesByIndex[index],
                showEmbeddedTranslations = showEmbeddedTranslations
            )
            if (translation == line.translation) line else line.copy(translation = translation)
        }
        if (bilingualDisplayEnabled) {
            prepareBilingualLyricDisplay(translatedLines)
        } else {
            BilingualLyricDisplay(translatedLines, translatedLines.indices.toList())
        }
    }
    val displayLyrics = display.lyrics
    val lyricScrollSessionKey = remember(playbackSessionKey, lyrics) {
        resolveLyricScrollSessionKey(playbackSessionKey, lyrics)
    }

    // 播放位置每个 tick 都在变，只让当前行索引和激活行读取它；
    // 列表内容 lambda 不再捕获原始时间，整列歌词就不会跟着每个 tick 重建和重组
    val latestTimeMs = rememberUpdatedState(currentTimeMs)
    val currentIndex by rememberCurrentLyricLineIndex(displayLyrics, latestTimeMs, lyricOffsetMs)
    val listState = remember(lyricScrollSessionKey, stableEmbeddedViewport) {
        LazyListState(
            firstVisibleItemIndex = resolveInitialLyricScrollIndex(
                currentIndex = currentIndex,
                lyricsSize = displayLyrics.size,
                stabilizeViewport = stableEmbeddedViewport
            )
        )
    }
    var manualClearHoldIndex by remember(lyricScrollSessionKey) { mutableStateOf<Int?>(null) }
    var isAutoScrolling by remember(lyricScrollSessionKey) { mutableStateOf(false) }
    var lastUserInteracting by remember(lyricScrollSessionKey) { mutableStateOf(false) }

    val animateItemPlacement = shouldAnimateLyricItemPlacement()

    val autoScrollTarget = LyricAutoScrollTarget(
        lineIndex = currentIndex,
        lyricsSize = displayLyrics.size
    )
    val latestAutoScrollTarget by rememberUpdatedState(autoScrollTarget)
    val isUserInteracting by remember(listState) {
        derivedStateOf { listState.isScrollInProgress && !isAutoScrolling }
    }

    LaunchedEffect(
        lyricScrollSessionKey,
        currentIndex,
        displayLyrics.size,
        isUserInteracting,
        manualClearHoldIndex
    ) {
        if (!shouldAutoScrollLyricViewport(
                currentIndex = currentIndex,
                lyricsSize = displayLyrics.size,
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                isUserInteracting = isUserInteracting,
                manualScrollAnchorIndex = manualClearHoldIndex
            )
        ) {
            return@LaunchedEffect
        }

        val requestTarget = autoScrollTarget
        isAutoScrolling = true
        try {
            listState.animateScrollToItem(currentIndex)
        } finally {
            if (shouldFinishLyricAutoScroll(requestTarget, latestAutoScrollTarget)) {
                isAutoScrolling = false
            }
        }
    }

    LaunchedEffect(isUserInteracting, currentIndex) {
        if (isUserInteracting && !lastUserInteracting && currentIndex >= 0) {
            manualClearHoldIndex = currentIndex
        }
        lastUserInteracting = isUserInteracting
    }

    LaunchedEffect(currentIndex, isUserInteracting) {
        if (!isUserInteracting && manualClearHoldIndex != null && currentIndex != manualClearHoldIndex) {
            manualClearHoldIndex = null
        }
    }

    val shouldUseClearText = isUserInteracting ||
        shouldHoldLyricViewportForManualScroll(manualClearHoldIndex, currentIndex)
    val handleLyricClick: ((LyricEntry) -> Unit)? = onLyricClick?.let { callback ->
        { line ->
            manualClearHoldIndex = null
            callback(line)
        }
    }
    val handleLyricLongClick: ((LyricEntry) -> Unit)? = onLyricLongClick?.let { callback ->
        { line ->
            manualClearHoldIndex = null
            callback(line)
        }
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        val density = LocalDensity.current
        val centerPad = density.syncedLyricCenterPadding(maxHeight, centerPadding, fontSize)
        val maxTextWidth = (maxWidth - 48.dp).coerceAtLeast(0.dp)
        val embeddedOverflowPadding = resolveEmbeddedLyricHorizontalOverflowPadding(
            maxTextWidth = maxTextWidth,
            maxLineScale = if (visualEffectsEnabled) {
                1f
            } else {
                resolveEmbeddedLyricScale(isActive = true)
            }
        )
        val constrainedTextWidth = (maxTextWidth - embeddedOverflowPadding * 2)
            .coerceAtLeast(0.dp)
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = centerPad, bottom = centerPad),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .verticalEdgeFade(fadeHeight = edgeFadeHeight)
        ) {
            itemsIndexed(
                items = displayLyrics,
                key = { index, line ->
                    lyricScrollSessionKey to lyricListItemKey(index, line)
                }
            ) { index, line ->
                val sourceLine = lyrics[display.sourceIndices[index]]
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = centerPadding / 2, horizontal = 24.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .combinedClickable(
                            enabled = handleLyricClick != null || handleLyricLongClick != null,
                            onClick = { handleLyricClick?.invoke(sourceLine) },
                            onLongClick = { handleLyricLongClick?.invoke(sourceLine) }
                        )
                        .then(
                            if (animateItemPlacement) {
                                Modifier.animateItem()
                            } else {
                                Modifier.animateItem(placementSpec = null)
                            }
                        )
                        .padding(horizontal = embeddedOverflowPadding)
                        .widthIn(max = constrainedTextWidth),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val distance = abs(index - currentIndex)
                    val isActive = index == currentIndex
                    val clearPresentationProgress =
                        rememberLyricClearPresentationProgress(shouldUseClearText)

                    val playbackScaleTarget =
                        if (!visualEffectsEnabled) resolveEmbeddedLyricScale(isActive)
                        else if (isActive) visualSpec.activeScale
                        else scaleForDistance(distance, visualSpec)
                    val animatedPlaybackScale by if (visualEffectsEnabled) {
                        animateFloatWhenEnabled(
                            targetValue = playbackScaleTarget,
                            enabled = true,
                            label = "lyric_scale"
                        )
                    } else {
                        animateFloatAsState(
                            targetValue = playbackScaleTarget,
                            animationSpec = tween(
                                durationMillis = EMBEDDED_LINE_SCALE_DURATION_MS,
                                easing = FastOutSlowInEasing
                            ),
                            label = "embedded_lyric_scale"
                        )
                    }
                    val playbackScale = if (isActive && visualEffectsEnabled) {
                        1f
                    } else {
                        animatedPlaybackScale
                    }
                    val scale = interpolateLyricVisualValue(
                        playbackValue = playbackScale,
                        clearValue = 1f,
                        clearPresentationProgress = clearPresentationProgress
                    )

                    val playbackTilt =
                        if (!visualEffectsEnabled || isActive) {
                            0f
                        } else if (index < currentIndex) {
                            visualSpec.pageTiltDeg
                        } else {
                            -visualSpec.pageTiltDeg
                        }
                    val animatedPlaybackRotationX by animateFloatWhenEnabled(
                        targetValue = playbackTilt,
                        enabled = visualEffectsEnabled,
                        animationDurationMs = visualSpec.flipDurationMs,
                        label = "lyric_flip"
                    )
                    val rotationX = interpolateLyricVisualValue(
                        playbackValue = animatedPlaybackRotationX,
                        clearValue = 0f,
                        clearPresentationProgress = clearPresentationProgress
                    )

                    val playbackBlurRadiusPx =
                        if (isActive || !lyricBlurEnabled || !visualEffectsEnabled) {
                            0f
                        } else {
                            blurForDistance(distance, lyricBlurAmount)
                        }
                    val blurRadiusPx = interpolateLyricVisualValue(
                        playbackValue = playbackBlurRadiusPx,
                        clearValue = 0f,
                        clearPresentationProgress = clearPresentationProgress
                    )
                    val blurEffect = remember(blurRadiusPx) {
                        if (blurRadiusPx > 0.1f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            BlurEffect(blurRadiusPx, blurRadiusPx, TileMode.Clamp)
                        } else {
                            null
                        }
                    }
                    val shadowEffect = remember(blurRadiusPx, textColor) {
                        if (blurRadiusPx > 0.1f && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                            Shadow(
                                color = textColor.copy(alpha = 0.28f),
                                offset = Offset.Zero,
                                blurRadius = blurRadiusPx
                            )
                        } else {
                            null
                        }
                    }
                    val playbackTextAlpha = when {
                        isActive -> 1f
                        lyricBlurEnabled -> alphaForDistance(
                            distance,
                            blurInactiveAlphaNear,
                            blurInactiveAlphaFar
                        )
                        else -> alphaForDistance(
                            distance,
                            inactiveAlphaNear,
                            inactiveAlphaFar
                        )
                    }
                    val textAlpha = interpolateLyricVisualValue(
                        playbackValue = playbackTextAlpha,
                        clearValue = 1f,
                        clearPresentationProgress = clearPresentationProgress
                    )
                    val lyricTransformModifier = Modifier.graphicsLayer {
                        transformOrigin = if (visualEffectsEnabled) {
                            TransformOrigin(0.5f, if (index < currentIndex) 1f else 0f)
                        } else {
                            TransformOrigin(0.5f, 0.5f)
                        }
                        cameraDistance = 16f * density.density
                        this.rotationX = rotationX
                        scaleX = scale
                        scaleY = scale
                        renderEffect = blurEffect
                    }
                    val clearTextStyle = TextStyle(
                        color = textColor.copy(alpha = textAlpha),
                        fontSize = fontSize,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        shadow = shadowEffect,
                        lineHeight = resolveLyricLineHeight(
                            fontSize,
                            LYRIC_LINE_HEIGHT_MULTIPLIER
                        )
                    )

                    if (isActive) {
                        Box {
                            Box(
                                modifier = lyricTransformModifier.graphicsLayer {
                                    alpha = 1f - clearPresentationProgress
                                }
                            ) {
                                SyncedLyricsActiveLine(
                                    line = line,
                                    parallelParagraphReveal = bilingualDisplayEnabled,
                                    currentTimeMs = latestTimeMs.value,
                                    activeColor = textColor,
                                    inactiveColor = textColor.copy(alpha = 0.5f),
                                    fontSize = fontSize,
                                    fadeWidth = 12.dp,
                                    lyricOffsetMs = lyricOffsetMs,
                                    isPlaying = isPlaying,
                                    playbackSpeed = playbackSpeed,
                                    interpolatePlaybackPosition = interpolatePlaybackPosition,
                                    animateProgress = smoothActiveLineProgress && !interpolatePlaybackPosition
                                )
                            }
                            Text(
                                text = line.text,
                                modifier = lyricTransformModifier.graphicsLayer {
                                    alpha = clearPresentationProgress
                                },
                                style = clearTextStyle,
                                maxLines = Int.MAX_VALUE,
                                softWrap = true
                            )
                        }
                    } else {
                        Text(
                            text = line.text,
                            modifier = lyricTransformModifier,
                            style = clearTextStyle,
                            maxLines = Int.MAX_VALUE,
                            softWrap = true
                        )
                    }

                    val transText = line.translation
                    transText?.takeIf { it.isNotBlank() }?.let { translation ->
                        AnimatedLyricTranslation(
                            text = translation,
                            visible = shouldUseClearText || isActive,
                            transitionMode = resolveLyricTranslationTransitionMode(
                                isManualReveal = shouldUseClearText
                            ),
                            textColor = textColor,
                            lyricText = line.text,
                            lyricFontSize = fontSize,
                            fontSize = translationFontSize,
                            isLyricsPage = visualEffectsEnabled
                        )
                    }
                }
            }
        }
    }
}

internal fun lyricListItemKey(index: Int, line: LyricEntry): String {
    return "$index:${line.startTimeMs}:${line.endTimeMs}:${line.text}"
}
