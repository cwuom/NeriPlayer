package moe.ouom.neriplayer.ui.component.common

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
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
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.ui.theme.NeriMotion

private const val IconLeaveMillis = 90
private const val IconEnterMillis = 140
private const val CoverMillis = 320
private const val LateWaitMillis = 1_200L
private const val LateFadeMillis = 260

/** 图标变样时缩放着换过去，比如播放变成暂停、空心变成实心 */
@Composable
internal fun MorphIcon(icon: ImageVector, size: Dp, contentDescription: String? = null, tint: Color = LocalContentColor.current) = AnimatedContent(
    targetState = icon,
    transitionSpec = {
        ContentTransform(
            targetContentEnter = scaleIn(NeriMotion.bouncy(), initialScale = 0.5f) + fadeIn(tween(IconEnterMillis)),
            initialContentExit = scaleOut(tween(IconLeaveMillis), targetScale = 0.6f) + fadeOut(tween(IconLeaveMillis)),
            sizeTransform = null
        )
    },
    contentAlignment = Alignment.Center,
    label = "morph-icon"
) { shown ->
    // 正在让开的旧图标不再念出来
    Icon(shown, contentDescription.takeIf { shown == icon }, Modifier.size(size), tint = tint)
}

/** 换封面时新的叠在旧的上面浮出来，中间不会露出空白。[key] 没变时直接换成新的 */
@Composable
internal fun <T> CoverSwap(value: T, modifier: Modifier = Modifier, key: (T) -> Any? = { it }, content: @Composable (T) -> Unit) = AnimatedContent(
    targetState = value,
    modifier = modifier,
    contentKey = key,
    transitionSpec = {
        ContentTransform(
            targetContentEnter = fadeIn(tween(CoverMillis)) + scaleIn(NeriMotion.smooth(), initialScale = 0.94f),
            initialContentExit = fadeOut(tween(CoverMillis, delayMillis = CoverMillis / 2)),
            targetContentZIndex = 1f,
            sizeTransform = null
        )
    },
    contentAlignment = Alignment.Center,
    label = "cover-swap"
) { content(it) }

/**
 * “暂无歌词”这类话等一会儿再淡出来：刚换歌时歌词还在读，马上写出来只会闪一下
 *
 * [key] 变了就重新等
 */
@Composable
internal fun Modifier.appearLate(key: Any?): Modifier {
    val shown = remember(key) { Animatable(0f) }
    // 等的时间不算在动画里，系统关掉动画时也要等够
    LaunchedEffect(shown) {
        delay(LateWaitMillis)
        shown.animateTo(1f, tween(LateFadeMillis))
    }
    return graphicsLayer { alpha = shown.value }
}

/**
 * 换了一首歌这类变化之后，新内容从下面一点浮上来停稳
 *
 * 第一次出现时不动，旧内容也不会留着多画一份。还没停稳又换了，就从现在露出的样子接着走，连着切歌时字不会一直闪没。
 * [enabled] 为 false 时直接换
 */
@Composable
internal fun Modifier.settleOnChange(key: Any?, shift: Dp = 10.dp, enabled: Boolean = true): Modifier {
    if (!enabled) return this
    val last = remember { Settling(key) }
    val shown = remember(key) { last.turnTo(key) }
    LaunchedEffect(shown) { shown.animateTo(1f, NeriMotion.smooth()) }
    return graphicsLayer {
        alpha = shown.value.coerceIn(0f, 1f)
        translationY = shift.toPx() * (1f - shown.value)
    }
}

private class Settling(private var key: Any?) {
    private var shown = Animatable(1f)

    fun turnTo(next: Any?): Animatable<Float, AnimationVector1D> {
        if (next == key) return shown
        key = next
        shown = Animatable(shown.value.takeIf { it < SettledEnough } ?: 0f)
        return shown
    }
}

private const val SettledEnough = 0.85f
