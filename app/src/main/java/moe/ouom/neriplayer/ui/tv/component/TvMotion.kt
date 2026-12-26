package moe.ouom.neriplayer.ui.tv.component

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.theme.NeriMotion

private const val LeaveMillis = 110
private const val IconLeaveMillis = 90
private const val IconEnterMillis = 140
private const val TextShift = 3
private const val CoverMillis = 320

/**
 * 换上来的内容从旁边滑进来一点再停稳
 *
 * 旧内容直接让位，不会同时画两页，老车机和便宜的盒子也跟得上
 */
@Composable
internal fun Modifier.tvAppear(fromX: Dp = 0.dp, fromY: Dp = 0.dp): Modifier {
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, NeriMotion.smooth()) }
    return graphicsLayer {
        val rest = 1f - shown.value
        alpha = shown.value.coerceIn(0f, 1f)
        translationX = fromX.toPx() * rest
        translationY = fromY.toPx() * rest
    }
}

/** 图标变样时缩放着换过去，比如播放变成暂停、空心变成实心 */
@Composable
internal fun TvMorphIcon(icon: ImageVector, size: Dp, contentDescription: String? = null, tint: Color = LocalContentColor.current) = AnimatedContent(
    targetState = icon,
    transitionSpec = {
        ContentTransform(
            targetContentEnter = scaleIn(NeriMotion.bouncy(), initialScale = 0.5f) + fadeIn(tween(IconEnterMillis)),
            initialContentExit = scaleOut(tween(IconLeaveMillis), targetScale = 0.6f) + fadeOut(tween(IconLeaveMillis)),
            sizeTransform = null
        )
    },
    contentAlignment = Alignment.Center,
    label = "tv_icon"
) { shown -> Icon(shown, contentDescription, Modifier.size(size), tint = tint) }

/** 换歌时旧的歌名往上让开，新的从下面跟上来。[key] 没变只是补全了资料时直接换字 */
@Composable
internal fun <T> TvSwap(value: T, key: (T) -> Any?, modifier: Modifier = Modifier, contentAlignment: Alignment = Alignment.TopStart, content: @Composable (T) -> Unit) =
    AnimatedContent(
        targetState = value,
        modifier = modifier,
        contentKey = key,
        transitionSpec = {
            (slideInVertically(NeriMotion.smooth()) { it / TextShift } + fadeIn(tween(LeaveMillis * 2, delayMillis = LeaveMillis / 2))) togetherWith
                (slideOutVertically(tween(LeaveMillis)) { -it / TextShift } + fadeOut(tween(LeaveMillis))) using SizeTransform(clip = false)
        },
        contentAlignment = contentAlignment,
        label = "tv_swap"
    ) { content(it) }

/** 换封面时新的叠在旧的上面浮出来，中间不会露出空白 */
@Composable
internal fun TvCoverSwap(url: String?, modifier: Modifier = Modifier, content: @Composable (String?) -> Unit) = AnimatedContent(
    targetState = url,
    modifier = modifier,
    transitionSpec = {
        ContentTransform(
            targetContentEnter = fadeIn(tween(CoverMillis)) + scaleIn(NeriMotion.smooth(), initialScale = 0.94f),
            initialContentExit = fadeOut(tween(CoverMillis, delayMillis = CoverMillis / 2)),
            targetContentZIndex = 1f,
            sizeTransform = null
        )
    },
    contentAlignment = Alignment.Center,
    label = "tv_cover"
) { content(it) }
