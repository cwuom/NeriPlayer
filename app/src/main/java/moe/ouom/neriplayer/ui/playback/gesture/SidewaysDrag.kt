package moe.ouom.neriplayer.ui.playback.gesture

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import kotlin.math.abs
import kotlin.math.sign

/** 手指停了这么久才抬起来，前面走得再快也不算甩 */
private const val STILL_MILLIS = 40L

/** 松手的时候。[speed] 是每秒往右走多少像素；[sideways] 为 false 时整段路其实是上下走的 */
internal class SidewaysRelease(val speed: Float, val sideways: Boolean)

/** 左右拖动的几个时刻，位移的单位都是像素，往右为正 */
internal interface SidewaysDrag {
    /** 手指刚按下来时是 true，还不知道要做什么；抬起来，或者确定不归这里管了是 false */
    fun touch(down: Boolean) = Unit
    fun start()
    fun move(amount: Float)
    fun end(release: SidewaysRelease)

    /** 手势被系统或别的控件收走了 */
    fun cancel()
}

/**
 * 只认左右方向的拖动
 *
 * 系统自带的横向拖动只看左右走了多远，斜着往下拉时也会抢到手。这里先比两个方向：
 * 上下走得一样多或者更多时整段手势都不碰，留给外面的下拉关闭和滚动
 */
internal suspend fun PointerInputScope.detectSidewaysDrag(drag: SidewaysDrag) = awaitEachGesture {
    val track = SidewaysTrack(awaitFirstDown(requireUnconsumed = false).id)
    drag.touch(true)
    try {
        followTouch(track, drag)
    } finally {
        drag.touch(false)
    }
}

private suspend fun AwaitPointerEventScope.followTouch(track: SidewaysTrack, drag: SidewaysDrag) {
    val over = awaitSidewaysSlop(track) ?: return
    var release: SidewaysRelease? = null
    drag.start()
    try {
        drag.move(over)
        release = followSideways(track, drag::move)
    } finally {
        // 拖到一半这里不再接收手势时（房间突然不让成员换歌）协程会被取消，也算没有拖过
        if (release == null) drag.cancel() else drag.end(release)
    }
}

/** 一根手指走过的路。它抬起来而别的还按着时接着看另一根，位移照样往下加 */
private class SidewaysTrack(var finger: PointerId) {
    private val velocity = VelocityTracker()
    private var movedAt = 0L
    var moved = Offset.Zero
        private set

    fun add(change: PointerInputChange): Offset {
        val step = change.positionChange()
        moved += step
        velocity.addPointerInputChange(change)
        if (step.x != 0f) movedAt = change.uptimeMillis
        return step
    }

    fun handOver(finger: PointerId) {
        this.finger = finger
        velocity.resetTracking()
    }

    fun release(up: PointerInputChange) = SidewaysRelease(
        speed = if (up.uptimeMillis - movedAt > STILL_MILLIS) 0f else velocity.calculateVelocity().x,
        sideways = abs(moved.x) > abs(moved.y)
    )
}

/** 确定是左右拖动时返回越过门槛的那一点位移，不是或者被别人拿走了时返回 null */
private suspend fun AwaitPointerEventScope.awaitSidewaysSlop(track: SidewaysTrack): Float? {
    val slop = viewConfiguration.touchSlop
    while (true) {
        val change = awaitChange(track)
        if (change == null || change.isConsumed || !change.pressed) return null
        track.add(change)
        val (x, y) = track.moved
        if (abs(y) > slop && abs(y) >= abs(x)) return null
        if (abs(x) > slop) {
            change.consume()
            return x - slop * sign(x)
        }
        // 这一下还分不出方向，外面的控件可能已经要走了
        if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.id == track.finger && it.isConsumed }) return null
    }
}

/** 一直跟到松手，中途被收走时返回 null */
private suspend fun AwaitPointerEventScope.followSideways(track: SidewaysTrack, move: (Float) -> Unit): SidewaysRelease? {
    while (true) {
        val change = awaitChange(track)
        if (change == null || change.isConsumed) return null
        if (!change.pressed) return track.release(change)
        val step = track.add(change)
        // 上下的也一起收下，不然外面的滚动会在半路接手
        change.consume()
        if (step.x != 0f) move(step.x)
    }
}

/** 跟着的手指的下一次变化。它抬起来而别的还按着时换一根接着跟 */
private suspend fun AwaitPointerEventScope.awaitChange(track: SidewaysTrack): PointerInputChange? {
    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == track.finger } ?: return null
        val other = if (change.pressed) null else event.changes.firstOrNull { it.pressed }
        if (other == null) return change
        track.handOver(other.id)
    }
}
