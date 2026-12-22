package moe.ouom.neriplayer.ui.screen.nowplaying

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import moe.ouom.neriplayer.common.R as CoreCommonR
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

// 拖进度条时手指常滑出 48dp 触摸区, 过小的阈值会把调进度误判成切页或返回 (#717)
internal val NowPlayingPageSwipeThreshold = 96.dp

internal enum class NowPlayingPageSwipeDirection { Left, Right }

/** 和切页手势一样，仅在有歌词且可从封面切页时提供入口。 */
internal fun nowPlayingLyricsPageAction(
    tabletLandscape: Boolean,
    isLyricsMode: Boolean,
    hasLyrics: Boolean,
    showLyrics: (Boolean) -> Unit
): (() -> Unit)? = if (tabletLandscape || isLyricsMode || !hasLyrics) null else ({ showLyrics(true) })

/** 工具栏上的歌词按钮在封面页和歌词页之间来回切；平板横屏两栏同时显示，不需要它。 */
internal fun nowPlayingLyricsToggle(
    tabletLandscape: Boolean,
    isLyricsMode: Boolean,
    showLyrics: (Boolean) -> Unit
): (() -> Unit)? = if (tabletLandscape) null else ({ showLyrics(!isLyricsMode) })

internal fun isNowPlayingPageSwipe(
    totalDragPx: Float,
    thresholdPx: Float,
    direction: NowPlayingPageSwipeDirection
): Boolean = when (direction) {
    NowPlayingPageSwipeDirection.Left -> totalDragPx <= -thresholdPx
    NowPlayingPageSwipeDirection.Right -> totalDragPx >= thresholdPx
}

/**
 * 横向切页手势: 只在抬手时按累计位移判断, 中途回拖或被系统取消都不触发
 */
@Composable
internal fun Modifier.nowPlayingPageSwipe(
    key: Any?,
    direction: NowPlayingPageSwipeDirection,
    onSwipe: () -> Unit
): Modifier {
    val label = stringResource(
        if (direction == NowPlayingPageSwipeDirection.Left) CoreCommonR.string.lyrics_title
        else CoreCommonR.string.lyrics_back_to_cover
    )
    return semantics {
        customActions = listOf(CustomAccessibilityAction(label) {
            onSwipe()
            true
        })
    }.pageSwipeInput(key, direction, onSwipe)
}

private fun Modifier.pageSwipeInput(
    key: Any?,
    direction: NowPlayingPageSwipeDirection,
    onSwipe: () -> Unit
): Modifier = pointerInput(key, direction) {
    val thresholdPx = NowPlayingPageSwipeThreshold.toPx()
    var totalDragPx = 0f
    detectHorizontalDragGestures(
        onDragStart = { totalDragPx = 0f },
        onDragCancel = { totalDragPx = 0f },
        onDragEnd = {
            val shouldSwipe = isNowPlayingPageSwipe(totalDragPx, thresholdPx, direction)
            totalDragPx = 0f
            if (shouldSwipe) onSwipe()
        },
        onHorizontalDrag = { _, dragAmount -> totalDragPx += dragAmount }
    )
}
