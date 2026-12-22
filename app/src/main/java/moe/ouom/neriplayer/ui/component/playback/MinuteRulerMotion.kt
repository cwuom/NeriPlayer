package moe.ouom.neriplayer.ui.component.playback

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring

private const val VelocitySearchSteps = 30
private const val EdgeSlackPx = 0.5f
private const val LightTickGapMs = 24L

/** 震得重的那一下要留够时间，紧跟着的轻震会把它打断。 */
private const val HeavyTickGapMs = 60L

/**
 * 松手后一段惯性滑到底：先算出会停在哪，再把初速度微调到正好停在整分钟上。
 * 分成“先滑行、再对齐”两段的话，快停下时会顿一下。
 */
internal class MinuteRulerFling(
    private val state: MinuteRulerState,
    private val decay: DecayAnimationSpec<Float>
) : FlingBehavior {
    override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
        state.gliding = true
        try {
            return glide(initialVelocity)
        } finally {
            state.gliding = false
        }
    }

    private suspend fun ScrollScope.glide(velocity: Float): Float {
        val coast = decay.calculateTargetValue(0f, velocity)
        // 会滑出头时照原速度走，到头停住
        if (!state.canTravel(coast)) return coastBy(velocity)
        val distance = state.distanceToWholeMinute(coast)
        if (abs(coast) < state.tickWidthPx || distance * velocity <= 0f) {
            settleBy(distance)
            return 0f
        }
        return coastBy(decay.velocityToTravel(distance))
    }

    private suspend fun ScrollScope.coastBy(velocity: Float): Float {
        var travelled = 0f
        var left = 0f
        AnimationState(initialValue = 0f, initialVelocity = velocity).animateDecay(decay) {
            val step = value - travelled
            travelled = value
            if (abs(step - scrollBy(step)) > EdgeSlackPx) {
                left = this.velocity
                cancelAnimation()
            }
        }
        return left
    }

    private suspend fun ScrollScope.settleBy(distance: Float) {
        var travelled = 0f
        AnimationState(initialValue = 0f).animateTo(distance, spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = 0.1f)) {
            scrollBy(value - travelled)
            travelled = value
        }
    }
}

/** 惯性正好滑过 [distance] 需要的初速度。滑行距离随速度单调增加，二分即可。 */
internal fun DecayAnimationSpec<Float>.velocityToTravel(distance: Float): Float {
    val goal = abs(distance)
    var low = 0f
    var high = 1_000f
    while (calculateTargetValue(0f, high) < goal) high *= 2f
    repeat(VelocitySearchSteps) {
        val middle = (low + high) / 2f
        if (calculateTargetValue(0f, middle) < goal) low = middle else high = middle
    }
    return high * sign(distance)
}

/** 从 [from] 拨到 [to] 的震动：途中到过整十分钟就重一下，拨得快、中间跳过了几格也不会漏。 */
internal fun rulerHaptic(from: Int, to: Int): HapticFeedbackEffect {
    val reachedLabel = if (to > from) {
        to / LabelEveryMinutes > from / LabelEveryMinutes
    } else {
        (from - 1) / LabelEveryMinutes > (to - 1) / LabelEveryMinutes
    }
    return if (reachedLabel) HapticFeedbackEffect.Heavy else HapticFeedbackEffect.Tick
}

/** 手指拨动和松手后的滑行都震；点常用时长时刻度尺自己滚过去，不连着震。 */
@Composable
internal fun MinuteRulerHaptics(state: MinuteRulerState) {
    val context = LocalContext.current
    val dragged by state.list.interactionSource.collectIsDraggedAsState()
    val byHand by rememberUpdatedState(dragged)
    LaunchedEffect(state, context) {
        var last = state.minutes
        snapshotFlow { state.minutes }.drop(1).conflate().collect { minutes ->
            val effect = rulerHaptic(last, minutes)
            last = minutes
            if (byHand || state.gliding) {
                context.performHapticFeedback(effect)
                delay(if (effect == HapticFeedbackEffect.Heavy) HeavyTickGapMs else LightTickGapMs)
            }
        }
    }
}
