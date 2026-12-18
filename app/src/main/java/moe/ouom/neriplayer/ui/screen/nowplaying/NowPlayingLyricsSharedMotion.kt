@file:OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)

package moe.ouom.neriplayer.ui.screen.nowplaying

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionDefaults
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColor
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.zIndex

internal enum class NowPlayingLyricsSharedTransitionElement(
    val key: String
) {
    BACK("btn_back"),
    COVER("cover_image"),
    ARTIST("song_artist"),
    PROGRESS("progress_bar"),
    PREVIOUS("player_previous"),
    PLAY("play_button"),
    NEXT("player_next")
}

private val OrdinaryLyricsEnterTransition = fadeIn()
private val OrdinaryLyricsExitTransition = fadeOut()
private val OrdinaryLyricsSizeTransform = SizeTransform()

internal val LocalNowPlayingLyricsBoundsTransform = compositionLocalOf {
    SharedTransitionDefaults.BoundsTransform
}
internal val LocalNowPlayingLyricsEnterTransition = compositionLocalOf {
    OrdinaryLyricsEnterTransition
}
internal val LocalNowPlayingLyricsExitTransition = compositionLocalOf {
    OrdinaryLyricsExitTransition
}

// 预览直接定位普通切页的 spring 时间线，松手后继续同一条曲线
private val PredictiveLyricsBoundsTransform = SharedTransitionDefaults.BoundsTransform
private val PredictiveLyricsEnterTransition = OrdinaryLyricsEnterTransition
private val PredictiveLyricsExitTransition = OrdinaryLyricsExitTransition
private val PredictiveLyricsSizeTransform = OrdinaryLyricsSizeTransform

@Composable
internal fun NowPlayingLyricsSharedMotion(previewActive: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalNowPlayingLyricsBoundsTransform provides nowPlayingLyricsBoundsTransform(previewActive),
        LocalNowPlayingLyricsEnterTransition provides nowPlayingLyricsEnterTransition(previewActive),
        LocalNowPlayingLyricsExitTransition provides nowPlayingLyricsExitTransition(previewActive),
        content = content
    )
}

private fun nowPlayingLyricsBoundsTransform(previewActive: Boolean): BoundsTransform =
    if (previewActive) PredictiveLyricsBoundsTransform else SharedTransitionDefaults.BoundsTransform

private fun nowPlayingLyricsEnterTransition(previewActive: Boolean): EnterTransition =
    if (previewActive) PredictiveLyricsEnterTransition else OrdinaryLyricsEnterTransition

private fun nowPlayingLyricsExitTransition(previewActive: Boolean): ExitTransition =
    if (previewActive) PredictiveLyricsExitTransition else OrdinaryLyricsExitTransition

internal fun nowPlayingLyricsSizeTransform(previewActive: Boolean): SizeTransform =
    if (previewActive) PredictiveLyricsSizeTransform else OrdinaryLyricsSizeTransform

/**
 * 封面页和歌词页底部同一个按钮的位置动画，切换时只画一份。
 * 两页各画一份叠在一起时，按钮半透明的底色会变亮，切完又跳回来；没有转场环境时不做处理
 */
@Composable
internal fun Modifier.nowPlayingToolbarElement(
    key: String,
    scope: SharedTransitionScope?,
    visibility: AnimatedVisibilityScope?
): Modifier {
    if (scope == null || visibility == null) return this
    return with(scope) {
        this@nowPlayingToolbarElement.sharedElement(
            rememberSharedContentState(key = key),
            animatedVisibilityScope = visibility,
            boundsTransform = LocalNowPlayingLyricsBoundsTransform.current
        ).zIndex(1f)
    }
}

/** 只画一份以后颜色也要自己过渡：从另一页的颜色变到这一页的颜色 */
@Composable
internal fun nowPlayingToolbarTint(
    visibility: AnimatedVisibilityScope?,
    tint: Color,
    otherPageTint: Color
): Color {
    if (visibility == null) return tint
    val color by visibility.transition.animateColor(label = "toolbar_tint") { state ->
        if (state == EnterExitState.Visible) tint else otherPageTint
    }
    return color
}
