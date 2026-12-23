package moe.ouom.neriplayer.ui.playback.gesture

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import kotlin.math.abs
import moe.ouom.neriplayer.mod.manifest.GestureKind

private const val MAX_FINGERS = 2
private const val TWO_FINGER_TAP_MILLIS = 300L

internal val oneFingerSwipes = setOf(GestureKind.SwipeLeft, GestureKind.SwipeRight)
internal val twoFingerSwipes = setOf(
    GestureKind.TwoFingerSwipeLeft, GestureKind.TwoFingerSwipeRight, GestureKind.TwoFingerSwipeUp, GestureKind.TwoFingerSwipeDown
)

/** 从手指落下到全部抬起，走了多远。只记位移，不记在哪里 */
internal class GestureTrack(down: PointerInputChange, private val slop: Float) {
    private val starts = HashMap<PointerId, Offset>().apply { put(down.id, down.position) }
    private val begin = down.uptimeMillis

    /** 所有手指位移的平均。两根手指捏合时互相抵消，不会当成滑动 */
    var moved = Offset.Zero
        private set
    var left = false
        private set
    var millis = 0L
        private set
    val fingers: Int get() = starts.size

    /** 返回假时这一次不再算手势：系统的返回手势收走了、手指太多，或者滑到一半又放下一根 */
    fun add(changes: List<PointerInputChange>): Boolean {
        if (changes.any { it.isConsumed }) return false
        millis = changes.maxOf { it.uptimeMillis } - begin
        if (changes.any { it.changedToDownIgnoreConsumed() }) {
            if (left) return false
            // 第二根手指落下时重新量起，第一根之前的抖动不算
            changes.forEach { starts[it.id] = it.position }
            return fingers <= MAX_FINGERS
        }
        // 先抬起一根以后，另一根怎么动都不算
        if (changes.size == fingers) follow(changes)
        return true
    }

    private fun follow(changes: List<PointerInputChange>) {
        val moves = changes.map { it.position - starts.getValue(it.id) }
        moved = moves.reduce(Offset::plus) / moves.size.toFloat()
        left = left || moves.any { it.getDistance() >= slop }
    }

    val isHorizontal: Boolean get() = abs(moved.x) > abs(moved.y)

    /** 现在正往哪边滑，还没离开原地时是 null */
    val heading: GestureKind?
        get() = when {
            !left -> null
            fingers == 1 -> if (!isHorizontal) null else if (moved.x < 0) GestureKind.SwipeLeft else GestureKind.SwipeRight
            isHorizontal -> if (moved.x < 0) GestureKind.TwoFingerSwipeLeft else GestureKind.TwoFingerSwipeRight
            else -> if (moved.y < 0) GestureKind.TwoFingerSwipeUp else GestureKind.TwoFingerSwipeDown
        }

    /** 全部抬起时算哪一种。单根手指的点按要看前后两次，不在这里认 */
    fun result(swipe: Float, twoFingerSwipe: Float): GestureKind? {
        val distance = if (isHorizontal) abs(moved.x) else abs(moved.y)
        return when {
            fingers == MAX_FINGERS && !left -> GestureKind.TwoFingerTap.takeIf { millis < TWO_FINGER_TAP_MILLIS }
            distance >= (if (fingers == 1) swipe else twoFingerSwipe) -> heading
            else -> null
        }
    }

    fun isTap(longPressMillis: Long): Boolean = fingers == 1 && !left && millis < longPressMillis
}
