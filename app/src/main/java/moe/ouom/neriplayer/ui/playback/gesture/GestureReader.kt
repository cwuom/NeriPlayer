package moe.ouom.neriplayer.ui.playback.gesture

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangedIgnoreConsumed
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.mod.manifest.GestureArea
import moe.ouom.neriplayer.mod.manifest.GestureKind
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPageSwipeThreshold

private val TwoFingerSwipeThreshold = 64.dp
private val DoubleTapReach = 48.dp

/** 封面和歌词自己的点击处已经在认的，见 [modCoverTaps]、[modLyricHold] 和 [modCoverDrag] */
private val readElsewhere = mapOf(
    GestureArea.Cover to setOf(GestureKind.Tap, GestureKind.DoubleTap, GestureKind.LongPress, GestureKind.Drag),
    GestureArea.Lyrics to setOf(GestureKind.LongPress),
    GestureArea.Player to emptySet()
)

/**
 * 认出 [area] 上模组要的手势，没有模组要时原样返回
 *
 * 只听的手势不碰触摸事件，应用照常处理。由模组接手的，手指走出一小段、方向定下来以后才拦下，
 * 所以上下滚动歌词、下滑收起播放页、系统的返回手势都不受影响
 */
@Composable
internal fun Modifier.modGestures(area: GestureArea): Modifier {
    val gestures = LocalModGestures.current ?: return this
    val here = GestureKind.entries.toSet() - readElsewhere.getValue(area)
    // 播放页要手势时，封面和歌词也要挂上，才能告诉它这根手指不归它
    val claims = area != GestureArea.Player && gestures.wantsAny(GestureArea.Player, GestureKind.entries.toSet())
    if (!claims && !gestures.wantsAny(area, here)) return this
    val haptics = LocalHapticFeedback.current
    return pointerInput(gestures, area) { AreaReader(this, gestures, area, here, haptics).run() }
}

private class AreaReader(
    private val input: PointerInputScope, private val gestures: ModGestures, private val area: GestureArea,
    private val here: Set<GestureKind>, private val haptics: HapticFeedback
) {
    private class Tap(val change: PointerInputChange)

    private val slop = input.viewConfiguration.touchSlop
    private val longPressMillis = input.viewConfiguration.longPressTimeoutMillis
    private val swipe = with(input) { NowPlayingPageSwipeThreshold.toPx() }
    private val twoFingerSwipe = with(input) { TwoFingerSwipeThreshold.toPx() }
    private val reach = with(input) { DoubleTapReach.toPx() }
    private var lastTap: Tap? = null

    suspend fun run() = input.awaitEachGesture { read() }

    private suspend fun AwaitPointerEventScope.read() {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val second = isSecondTap(down)
        lastTap = null
        if (second && area == GestureArea.Lyrics && gestures.takes(area, GestureKind.DoubleTap)) {
            // 第二下不再点到歌词上，滚动不受影响
            gestures.forgetTap()
            down.consume()
        }
        awaitPointerEvent(PointerEventPass.Main)
        if (area != GestureArea.Player) gestures.claimed = down.id else if (down.isConsumed || gestures.claimed == down.id) return
        if (!gestures.wantsAny(area, here)) return
        val track = GestureTrack(down, slop)
        val up = follow(down, track) ?: return
        val kind = track.result(swipe, twoFingerSwipe)
        when {
            kind != null -> gestures.perform(area, kind)
            !track.isTap(longPressMillis) -> Unit
            second -> gestures.perform(area, GestureKind.DoubleTap)
            else -> lastTap = Tap(up)
        }
    }

    private fun isSecondTap(down: PointerInputChange): Boolean {
        val first = lastTap?.change ?: return false
        val config = input.viewConfiguration
        return down.uptimeMillis - first.uptimeMillis in config.doubleTapMinTimeMillis..config.doubleTapTimeoutMillis &&
            (down.position - first.position).getDistance() < reach
    }

    /** 跟到全部抬起，返回最后抬起的那一根。中途不算手势了返回 null */
    private suspend fun AwaitPointerEventScope.follow(down: PointerInputChange, track: GestureTrack): PointerInputChange? {
        var owned = false
        while (true) {
            val event = awaitUnlessHeld(track) ?: return held()
            if (!track.add(event.changes)) return null
            if (track.fingers > 1 && takesTwoFingers(track)) event.consume()
            awaitPointerEvent(PointerEventPass.Main)
            if (track.fingers == 1) {
                // 列表在滚动，或者手指在拖一个滑块
                if (!owned && event.changes.any { it.pressed && it.isConsumed && it.positionChangedIgnoreConsumed() }) return null
                owned = owned || track.heading?.let { gestures.takes(area, it) } == true
                if (owned) event.consume()
            }
            if (event.changes.none { it.pressed }) return event.changes.first()
        }
    }

    /** 按住不动到了长按的时间时是 null */
    private suspend fun AwaitPointerEventScope.awaitUnlessHeld(track: GestureTrack): PointerEvent? {
        val waits = GestureKind.LongPress in here && gestures.wants(area, GestureKind.LongPress) && track.fingers == 1 && !track.left
        if (!waits) return awaitPointerEvent(PointerEventPass.Initial)
        return withTimeoutOrNull((longPressMillis - track.millis).coerceAtLeast(1L)) { awaitPointerEvent(PointerEventPass.Initial) }
    }

    private suspend fun AwaitPointerEventScope.held(): PointerInputChange? {
        if (!gestures.perform(area, GestureKind.LongPress)) return null
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        // 长按已经算数，松手前再怎么动都不触发别的
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            event.consume()
        } while (event.changes.any { it.pressed })
        return null
    }

    /** 方向还没定时先拦着，免得下面的列表抢先滚起来 */
    private fun takesTwoFingers(track: GestureTrack): Boolean =
        track.heading?.let { gestures.takes(area, it) } ?: (gestures.takesAny(area, twoFingerSwipes) || gestures.takes(area, GestureKind.TwoFingerTap))

    private fun PointerEvent.consume() = changes.forEach(PointerInputChange::consume)
}
