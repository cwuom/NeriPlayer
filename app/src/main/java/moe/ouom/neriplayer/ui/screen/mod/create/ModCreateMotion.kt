@file:OptIn(ExperimentalSharedTransitionApi::class)

package moe.ouom.neriplayer.ui.screen.mod.create

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.mod.ModCreateStep

/** 往前走从右边进来，往回走从左边进来。只滑一小段，配合淡入，不会整屏晃动 */
internal fun AnimatedContentTransitionScope<ModCreateStep>.stepTransition(): ContentTransform {
    val direction = if (targetState > initialState) 1 else -1
    val enter = slideInHorizontally(tween(STEP_MILLIS, easing = NeriMotion.EmphasizedDecelerate)) { direction * it / SLIDE_PART } +
        fadeIn(tween(STEP_MILLIS / 2, delayMillis = STEP_MILLIS / 6))
    val exit = slideOutHorizontally(tween(STEP_MILLIS, easing = NeriMotion.EmphasizedDecelerate)) { -direction * it / SLIDE_PART } +
        fadeOut(tween(STEP_MILLIS / 4))
    return (enter togetherWith exit).using(SizeTransform(clip = false))
}

/** 换图标时新的弹出来，旧的缩下去 */
internal fun swapTransition(): ContentTransform = popIn() togetherWith popOut()

private fun popIn(): EnterTransition = scaleIn(NeriMotion.bouncy(), initialScale = 0.5f) + fadeIn(tween(140))

private fun popOut(): ExitTransition = scaleOut(tween(120), targetScale = 0.7f) + fadeOut(tween(120))

/** 选中的起点，它的图标从卡片一路飞到后面每一步的标题上 */
internal class ModAvatarFlight(val shared: SharedTransitionScope, val visibility: AnimatedVisibilityScope)

internal val LocalModAvatarFlight = compositionLocalOf<ModAvatarFlight?> { null }

@Composable
internal fun Modifier.avatarFlight(key: String): Modifier {
    val flight = LocalModAvatarFlight.current ?: return this
    return with(flight.shared) {
        this@avatarFlight.sharedBounds(
            rememberSharedContentState(key), flight.visibility, enter = fadeIn(), exit = fadeOut(),
            boundsTransform = { _, _ -> NeriMotion.smooth() },
            resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.Fit)
        )
    }
}

/** 打开新建页的这一小会儿里，卡片依次浮上来；之后滚动、返回都不再重播 */
internal class ModEntrance(private val clock: () -> Long = System::nanoTime) {
    private val opened = clock()
    val playing: Boolean get() = clock() - opened < PLAY_NANOS

    private companion object {
        const val PLAY_NANOS = 500_000_000L
    }
}

@Composable
internal fun Modifier.rise(entrance: ModEntrance, index: Int): Modifier {
    val progress = remember { Animatable(if (entrance.playing) 0f else 1f) }
    LaunchedEffect(progress) {
        if (progress.value == 1f) return@LaunchedEffect
        delay(index.coerceAtMost(MAX_STAGGER) * STAGGER_MILLIS)
        progress.animateTo(1f, NeriMotion.smooth())
    }
    return graphicsLayer {
        alpha = progress.value.coerceIn(0f, 1f)
        translationY = (1f - progress.value) * 22.dp.toPx()
    }
}

/** 按下去轻轻缩一点，松手弹回来 */
@Composable
internal fun Modifier.pressable(shape: Shape, enabled: Boolean = true, onClick: () -> Unit): Modifier {
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.965f else 1f, NeriMotion.snappy(), label = "mod-create-press")
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }.clip(shape).clickable(interactions, LocalIndication.current, enabled, onClick = onClick)
}

private const val STEP_MILLIS = 380
private const val SLIDE_PART = 5
private const val MAX_STAGGER = 9
private const val STAGGER_MILLIS = 34L
