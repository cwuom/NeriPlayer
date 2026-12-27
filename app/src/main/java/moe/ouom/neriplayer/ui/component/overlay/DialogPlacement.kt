package moe.ouom.neriplayer.ui.component.overlay

import androidx.compose.animation.core.DeferredTargetAnimation
import androidx.compose.animation.core.ExperimentalAnimatableApi
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.round
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.ui.theme.NeriMotion

/**
 * 弹窗的窗口一开始就占满高度，键盘出现时只在窗口里挪动卡片
 *
 * 系统让弹窗的窗口跟着内容变高，并且始终居中。要是把给键盘让出的高度算进内容，窗口就会往下长，
 * 和键盘重叠得更多，又得再让一截：每一轮只补上还差的一半，卡片一跳一跳地上去，少来一次通知就停在半路，
 * 按钮留在键盘后面。窗口的大小和键盘无关，一次排版就能到位
 *
 * [compact] 的弹窗（横屏和小窗）高度一变就可能换一种排法。跟着键盘一点点缩的话，会先挪上去，换完排法又挪一次。
 * 所以键盘一动就照它停下来的高度排好，之后只挪位置
 *
 * 由系统避开状态栏的弹窗不用这一套，那里没有输入框
 */
@OptIn(ExperimentalLayoutApi::class)
internal fun Modifier.dialogPlacement(properties: DialogProperties, compact: Boolean, onDismissRequest: () -> Unit): Modifier =
    if (properties.decorFitsSystemWindows) this else composed {
        // 修饰符是在页面里拼好的，留到弹窗里再展开，量到的才是弹窗自己这个窗口的边距
        val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
        val keyboard = WindowInsets.imeAnimationTarget
        val scope = rememberCoroutineScope()
        val follower = remember(scope) { KeyboardFollower(scope) }
        val card = remember { DialogCard() }
        val dismiss by rememberUpdatedState(onDismissRequest)
        // 卡片上下的空处也在窗口里，系统不再把点在那里当成点了弹窗外面。和系统一样，按下和抬起都在外面才算
        val outside = if (!properties.dismissOnClickOutside) Modifier else Modifier.pointerInput(card) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val up = if (down.position in card) null else waitForUpOrCancellation()
                if (up != null && up.position !in card) dismiss()
            }
        }
        // 内容比窗口还高时，Compose 会把窗口换成全屏，沉浸播放页藏起来的状态栏就会跟着跳出来。
        // 自定宽度的弹窗为了试探这一点，量内容时多给了一像素
        val spare = if (properties.usePlatformDefaultWidth) 0 else 1
        outside.consumeWindowInsets(WindowInsets.safeDrawing).layout { measurable, constraints ->
            with(card) { place(measurable, constraints, bars, spare, follower.follow(keyboard.getBottom(this@layout)), compact) }
        }
    }

/** 弹窗让出的键盘高度，正从 [from] 走到 [to] */
internal data class KeyboardMotion(val shown: Int, val from: Int, val to: Int) {
    /** 从 [start] 挪到 [end]，和键盘走到同样的地方 */
    fun between(start: Int, end: Int): Int = if (from == to) end else start + (end - start) * (shown - from) / (to - from)

    /** 键盘走到了 [shown]。半路上换了要停的高度，就从这里重新算起 */
    fun advance(shown: Int, to: Int) = KeyboardMotion(shown, if (shown == to) to else if (to == this.to) from else shown, to)
}

/**
 * 键盘要停在多高，系统一开始就会说。弹窗自己走过去，快慢和系统的键盘动画一样
 *
 * 系统每一帧报的高度靠不住：忙的时候会把动画从头再放一遍，卡片跟着退回去。偶尔还漏掉最后一步，卡片就停在半路，
 * 按钮留在键盘后面
 */
@OptIn(ExperimentalAnimatableApi::class)
private class KeyboardFollower(private val scope: CoroutineScope) {
    private val height = DeferredTargetAnimation(Int.VectorConverter)
    private var motion: KeyboardMotion? = null

    fun follow(target: Int): KeyboardMotion {
        val shown = height.updateTarget(target, scope, KeyboardSpec)
        return (motion?.advance(shown, target) ?: KeyboardMotion(shown, shown, target)).also { motion = it }
    }

    private companion object {
        val KeyboardSpec = tween<Int>(285, easing = NeriMotion.Emphasized)
    }
}

private class DialogCard {
    private var bounds = IntRect.Zero
    private var window = 0
    private var keyboard = 0

    /** 键盘开始动的时候卡片的顶边 */
    private var start = 0

    operator fun contains(position: Offset): Boolean = bounds.contains(position.round())

    /** [compact] 的卡片一开始就按键盘停下来的高度排，再从原来的位置挪过去，别的一路跟着键盘变 */
    fun MeasureScope.place(
        measurable: Measurable, constraints: Constraints, bars: WindowInsets, spare: Int, motion: KeyboardMotion, compact: Boolean
    ): MeasureResult {
        val left = bars.getLeft(this, layoutDirection)
        val top = bars.getTop(this)
        val bottom = maxOf(bars.getBottom(this), if (compact) motion.to else motion.shown)
        val sides = left + bars.getRight(this, layoutDirection)
        val placeable = measurable.measure(constraints.shrink(sides, top + bottom + spare))
        val width = placeable.width + sides
        // 预览和测试里窗口可能没有限制高度，那时跟着内容走
        val height = if (constraints.hasBoundedHeight) constraints.maxHeight - spare else placeable.height + top + bottom
        val goal = dialogCardTop(height, placeable.height, top, bottom)
        if (height != window) start = goal else if (motion.to != keyboard) start = bounds.top
        window = height
        keyboard = motion.to
        val y = if (compact) motion.between(start, goal) else goal
        bounds = IntRect(left, y, left + placeable.width, y + placeable.height)
        return layout(width, height) { placeable.place(left, y) }
    }

    private fun Constraints.shrink(width: Int, height: Int) = Constraints(
        maxWidth = if (hasBoundedWidth) (maxWidth - width).coerceAtLeast(0) else Constraints.Infinity,
        maxHeight = if (hasBoundedHeight) (maxHeight - height).coerceAtLeast(0) else Constraints.Infinity
    )
}

/** 平时在屏幕正中。键盘占住下半边以后，挪到状态栏和键盘之间的正中 */
internal fun dialogCardTop(window: Int, card: Int, top: Int, bottom: Int): Int =
    minOf((window - card) / 2, (top + window - bottom - card) / 2).coerceAtLeast(top)
