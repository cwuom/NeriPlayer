package moe.ouom.neriplayer.ui.playback.gesture

import android.animation.ValueAnimator
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.mod.ui.CoverPose
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 封面自己会随着手指歪和往里沉，不用再按普通按钮的样子缩一次 */
internal val LocalCoverGripped = staticCompositionLocalOf { false }

/** 按下去时缩小这么多 */
private const val SINK = 0.03f

/** 拖动时整排往后退这么多，松手再迎上来 */
private const val PULL_BACK = 0.05f

/** 按在封面的边上时歪多少度 */
private const val TILT_DEGREES = 11f

/**
 * 手指抓着封面的样子：按住哪里，哪里就往里沉；拖起来以后整排再往后退一点。松手都弹回原样
 *
 * 数值只能在图层里或者画的时候读，手指移动时不用重组
 */
@Stable
internal class CoverGrip(scope: CoroutineScope) {
    private val pull = GripSpring(scope)
    private val sink = GripSpring(scope)
    private var x by mutableFloatStateOf(0f)
    private var y by mutableFloatStateOf(0f)

    /** 手指按着的力度，弹回来时会稍微过头一点 */
    val pressed: Float get() = sink.value

    /** 封面朝哪边歪，两个方向都是 -1 到 1，已经算上了 [pressed] */
    val lean: Offset get() = Offset(x * sink.value, y * sink.value)

    /** [at] 是手指在封面上的位置，左上角是 (-1, -1)，右下角是 (1, 1) */
    fun press(at: Offset) {
        x = at.x.coerceIn(-1f, 1f)
        y = at.y.coerceIn(-1f, 1f)
        sink.to(1f, NeriMotion.spring(0.85f, 420f))
    }

    /** 左右移动时封面跟着走，按住的还是原来那里，所以只有上下会变 */
    fun move(up: Float) {
        y = up.coerceIn(-1f, 1f)
    }

    fun release() = sink.to(0f, NeriMotion.spring(0.42f, 210f))

    fun pullBack() = pull.to(1f, NeriMotion.spring(0.9f, 520f))

    fun comeForward() = pull.to(0f, NeriMotion.spring(0.62f, 230f))

    /** 在 [pose] 上再加上抓着的样子 */
    fun hold(pose: CoverPose) {
        val near = (1f - PULL_BACK * pull.value) * (1f - SINK * sink.value)
        pose.x *= near
        pose.y *= near
        pose.scale *= near
        pose.rotateX -= TILT_DEGREES * lean.y
        pose.rotateY += TILT_DEGREES * lean.x
    }
}

/** 系统里关掉了动画时一直是 0，封面不歪也不退 */
private class GripSpring(private val scope: CoroutineScope) {
    private var running: Job? = null
    private var speed = 0f
    var value by mutableFloatStateOf(0f)
        private set

    fun to(target: Float, spring: AnimationSpec<Float>) {
        running?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            value = 0f
            return
        }
        running = scope.launch {
            animate(value, target, speed, spring) { now, velocity ->
                value = now
                speed = velocity
            }
        }
    }
}

/** 只看不收，点一下、长按、拖动和下拉关闭都照常 */
internal fun Modifier.coverPress(deck: CoverDeck): Modifier = if (!deck.deep) this else pointerInput(deck) {
    awaitEachGesture {
        // 等这次按下传完一圈再看，不然点击拿走的这一下会被当成别的手势
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
        fun part(position: Offset) = Offset(position.x / size.width * 2f - 1f, position.y / size.height * 2f - 1f)
        deck.grip.press(part(down.position))
        try {
            followPress(deck, down.id) { deck.grip.move(part(it).y) }
        } finally {
            deck.grip.release()
        }
    }
}

/** 手指抬起来，或者被别的手势拿走时返回 */
private suspend fun AwaitPointerEventScope.followPress(deck: CoverDeck, finger: PointerId, moved: (Offset) -> Unit) {
    while (true) {
        val change = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == finger }
        if (change == null || !change.pressed || change.isConsumed && !deck.held) return
        moved(change.position)
    }
}
