package moe.ouom.neriplayer.ui.bigscreen.component

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.theme.NeriMotion

private const val LeaveMillis = 110
private const val TextShift = 3

/**
 * 换上来的内容从旁边滑进来一点再停稳
 *
 * 旧内容直接让位，不会同时画两页，老车机和便宜的盒子也跟得上
 */
@Composable
internal fun Modifier.bigAppear(fromX: Dp = 0.dp, fromY: Dp = 0.dp): Modifier {
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, NeriMotion.smooth()) }
    return graphicsLayer {
        val rest = 1f - shown.value
        alpha = shown.value.coerceIn(0f, 1f)
        translationX = fromX.toPx() * rest
        translationY = fromY.toPx() * rest
    }
}

/** 换歌时旧的歌名往上让开，新的从下面跟上来。[key] 没变只是补全了资料时直接换字 */
@Composable
internal fun <T> BigSwap(value: T, key: (T) -> Any?, modifier: Modifier = Modifier, contentAlignment: Alignment = Alignment.TopStart, content: @Composable (T) -> Unit) =
    AnimatedContent(
        targetState = value,
        modifier = modifier,
        contentKey = key,
        transitionSpec = {
            (slideInVertically(NeriMotion.smooth()) { it / TextShift } + fadeIn(tween(LeaveMillis * 2, delayMillis = LeaveMillis / 2))) togetherWith
                (slideOutVertically(tween(LeaveMillis)) { -it / TextShift } + fadeOut(tween(LeaveMillis))) using SizeTransform(clip = false)
        },
        contentAlignment = contentAlignment,
        label = "big_swap"
    ) { content(it) }
