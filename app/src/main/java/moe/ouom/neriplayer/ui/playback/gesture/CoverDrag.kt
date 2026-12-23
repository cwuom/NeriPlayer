package moe.ouom.neriplayer.ui.playback.gesture

import android.animation.ValueAnimator
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.sign
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.mod.manifest.GestureArea
import moe.ouom.neriplayer.mod.manifest.GestureKind
import moe.ouom.neriplayer.ui.theme.NeriMotion

private val FlingSpeed = 800.dp

/** 拖过封面宽度的这么多就算数 */
private const val COMMIT_FRACTION = 0.28f

/** 前后没有歌时拖不动多远 */
private const val RUBBER = 0.25f
private const val FADE = 0.85f

/** 模组没有换歌时，等这么久封面就回来 */
private const val SONG_WAIT_MILLIS = 1_500L

/**
 * 封面跟着手指左右走，松手时把方向告诉接手的模组
 *
 * 位移、淡出和换歌后从另一边进来都在这里画，模组只决定要不要换歌。没有模组接手时原样返回
 */
@Composable
internal fun Modifier.modCoverDrag(songKey: String?): Modifier {
    val gestures = LocalModGestures.current?.takeIf { it.takes(GestureArea.Cover, GestureKind.Drag) } ?: return this
    val scope = rememberCoroutineScope()
    val drag = remember(gestures, scope) {
        CoverDrag(scope, gestures.canStep) { forward -> gestures.perform(GestureArea.Cover, GestureKind.Drag, if (forward) "next" else "previous") }
    }
    SideEffect { drag.song.value = songKey }
    return pointerInput(drag) { readDrag(drag) }.graphicsLayer {
        translationX = drag.offset
        alpha = coverDragAlpha(drag.offset, size.width)
    }
}

internal fun coverDragAlpha(offset: Float, width: Float): Float =
    if (width <= 0f) 1f else (1f - abs(offset) / width * FADE).coerceIn(0f, 1f)

private suspend fun PointerInputScope.readDrag(drag: CoverDrag) {
    val velocity = VelocityTracker()
    detectHorizontalDragGestures(
        onDragStart = {
            velocity.resetTracking()
            drag.begin(size.width.toFloat())
        },
        onDragEnd = { drag.release(velocity.calculateVelocity().x, FlingSpeed.toPx()) },
        onDragCancel = drag::cancel
    ) { change, amount ->
        velocity.addPointerInputChange(change)
        drag.by(amount)
    }
}

/** 往左拖是下一首，往右拖是上一首 */
internal class CoverDrag(
    private val scope: CoroutineScope, private val canStep: (forward: Boolean) -> Boolean, private val step: (forward: Boolean) -> Unit
) {
    private var width = 1f
    private var dragged = 0f
    private var motion: Job? = null

    val song = MutableStateFlow<String?>(null)
    var offset by mutableFloatStateOf(0f)
        private set

    fun begin(width: Float) {
        this.width = width.coerceAtLeast(1f)
        // 正在回去的封面从现在的位置接着拖
        dragged = offset
        motion?.cancel()
    }

    fun by(amount: Float) {
        dragged += amount
        offset = if (canStep(dragged < 0)) dragged else dragged * RUBBER
    }

    /** [velocity] 是每秒走多少像素 */
    fun release(velocity: Float, fling: Float) {
        val forward = dragged < 0
        val far = abs(dragged) >= width * COMMIT_FRACTION
        val thrown = abs(velocity) >= fling && sign(velocity) == sign(dragged)
        // 往回甩是反悔了
        val regretted = abs(velocity) >= fling && sign(velocity) == -sign(dragged)
        if (dragged == 0f || regretted || !(far || thrown) || !canStep(forward)) return move { settle(0f, NeriMotion.smooth()) }
        val before = song.value
        step(forward)
        move {
            val exit = if (forward) -width else width
            settle(exit, NeriMotion.snappy())
            val changed = withTimeoutOrNull(SONG_WAIT_MILLIS.milliseconds) { song.first { it != before } } != null
            if (changed) offset = -exit
            settle(0f, NeriMotion.smooth())
        }
    }

    /** 手势被系统或别的控件收走了，不管拖了多远都不算数 */
    fun cancel() = move { settle(0f, NeriMotion.smooth()) }

    /** 系统里关掉了动画时直接到位 */
    private suspend fun settle(target: Float, spec: AnimationSpec<Float>) {
        if (ValueAnimator.areAnimatorsEnabled()) animate(offset, target, animationSpec = spec) { value, _ -> offset = value } else offset = target
    }

    private fun move(action: suspend () -> Unit) {
        motion?.cancel()
        motion = scope.launch { action() }
    }
}
