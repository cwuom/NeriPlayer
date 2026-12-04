package moe.ouom.neriplayer.ui.component.common

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.  If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.component.common.TabReorder
 * Created: 2026/12/04
 */

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriMotion

// 标签栏和外层卡片会裁剪越界内容，被拖的标签不能放大；改成其余标签缩小变淡来突出它
private const val TabRecedeScale = 0.06f
private const val TabRecedeAlpha = 0.4f
private val DefaultTabLiftPillInset = 6.dp

/**
 * 标签栏长按拖动排序。
 *
 * 拖动中只改本地预览顺序，松手后才交给 [onSettle] 保存；保存生效前外部顺序没变，
 * 继续显示预览顺序，避免松手瞬间先跳回旧顺序再跳到新顺序。
 * 位置都用 root 坐标，所以拖动中标签栏自己滚动也不会让被拖的标签离开手指。
 */
@Stable
class TabReorderState internal constructor() {
    internal var source: List<Any> = emptyList()
    internal var onSettle: (List<Any>) -> Unit = {}
    internal var moveEarlierLabel = ""
    internal var moveLaterLabel = ""
    private var preview by mutableStateOf<List<Any>?>(null)
    private var previewBase: List<Any>? = null
    private val slotLefts = HashMap<Any, Float>()
    private val slotWidths = HashMap<Any, Float>()
    private var startLeft = 0f
    private var orderAtStart: List<Any> = emptyList()

    var draggingKey by mutableStateOf<Any?>(null)
        private set
    internal var dragDelta by mutableFloatStateOf(0f)
        private set

    /** 当前应显示的顺序。外部顺序变了说明保存已生效（或被别处改了），以外部为准。 */
    val order: List<Any>
        get() {
            val current = preview ?: return source
            return if (previewBase == source) current else source
        }

    internal fun place(key: Any, left: Float, width: Float) {
        slotLefts[key] = left
        slotWidths[key] = width
    }

    internal fun dragLeft(): Float = startLeft + dragDelta

    internal fun start(key: Any) {
        val current = order
        startLeft = slotLefts[key] ?: return
        orderAtStart = current
        preview = current
        previewBase = source
        dragDelta = 0f
        draggingKey = key
    }

    /** 返回 true 表示越过了相邻标签、发生了换位。 */
    internal fun dragBy(dx: Float): Boolean {
        val key = draggingKey ?: return false
        dragDelta += dx
        val center = dragLeft() + (slotWidths[key] ?: return false) / 2f
        var moved = false
        while (true) {
            val current = preview ?: return moved
            val index = current.indexOf(key)
            val target = when {
                current.getOrNull(index + 1)?.let { center > slotCenter(it) } == true -> index + 1
                current.getOrNull(index - 1)?.let { center < slotCenter(it) } == true -> index - 1
                else -> return moved
            }
            preview = current.toMutableList().apply { add(target, removeAt(index)) }
            moved = true
        }
    }

    internal fun end() {
        val result = preview
        draggingKey = null
        dragDelta = 0f
        if (result != null && result != orderAtStart) onSettle(result) else preview = null
    }

    /** 读屏用：把 [key] 往前或往后挪一位并直接保存。 */
    internal fun moveBy(key: Any, step: Int): Boolean {
        val current = order
        val index = current.indexOf(key)
        val target = index + step
        if (index < 0 || target !in current.indices) return false
        val moved = current.toMutableList().apply { add(target, removeAt(index)) }
        preview = moved
        previewBase = source
        onSettle(moved)
        return true
    }

    private fun slotCenter(key: Any): Float =
        (slotLefts[key] ?: 0f) + (slotWidths[key] ?: 0f) / 2f
}

/** [moveEarlierLabel]、[moveLaterLabel] 是给读屏的前移、后移操作名。 */
@Composable
fun rememberTabReorderState(
    source: List<Any>,
    moveEarlierLabel: String,
    moveLaterLabel: String,
    onSettle: (List<Any>) -> Unit
): TabReorderState {
    val state = remember { TabReorderState() }
    state.source = source
    state.onSettle = rememberUpdatedState(onSettle).value
    state.moveEarlierLabel = moveEarlierLabel
    state.moveLaterLabel = moveLaterLabel
    return state
}

/**
 * 包住一个标签：长按后跟手拖动，其他标签换位时用弹簧滑到新位置，松手后落回。
 * 读屏的前移、后移操作挂在 [content] 收到的 Modifier 上，
 * 调用方要把它加到标签自己（能获得读屏焦点的节点）上。
 */
@Composable
fun ReorderableTabSlot(
    state: TabReorderState,
    key: Any,
    modifier: Modifier = Modifier,
    liftPillInset: Dp = DefaultTabLiftPillInset,
    content: @Composable (accessibilityModifier: Modifier) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settleOffset = remember { Animatable(0f) }
    var placedLeft by remember { mutableFloatStateOf(Float.NaN) }
    var placedIndex by remember { mutableIntStateOf(-1) }
    val dragging = state.draggingKey == key
    val lift by animateFloatAsState(
        targetValue = if (dragging) 1f else 0f,
        // 拿起要立刻有反馈，标签已经在跟手移动了
        animationSpec = NeriMotion.snappy(),
        label = "tab_reorder_lift"
    )
    val recede by animateFloatAsState(
        targetValue = if (state.draggingKey != null && !dragging) 1f else 0f,
        animationSpec = NeriMotion.snappy(),
        label = "tab_reorder_recede"
    )
    val liftColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val liftShape = remember(liftPillInset) { InsetPillShape(liftPillInset) }
    Box(
        propagateMinConstraints = true,
        modifier = modifier
            .zIndex(if (dragging || lift > 0f) 1f else 0f)
            // 可滚动标签栏滚动时只挪图层不重新摆放子项，onPlaced 收不到，要用全局位置回调
            .onGloballyPositioned { coordinates ->
                val left = coordinates.positionInRoot().x
                val index = state.order.indexOf(key)
                state.place(key, left, coordinates.size.width.toFloat())
                val previousLeft = placedLeft
                // 只在顺序变化时补位移动画，滚动引起的位置变化不需要
                if (!dragging && index != placedIndex && placedIndex >= 0 && !previousLeft.isNaN()) {
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        settleOffset.snapTo(settleOffset.value + previousLeft - left)
                        settleOffset.animateTo(0f, NeriMotion.smooth())
                    }
                }
                placedLeft = left
                placedIndex = index
            }
            .graphicsLayer {
                translationX = if (dragging) state.dragLeft() - placedLeft else settleOffset.value
                val scale = 1f - TabRecedeScale * recede
                scaleX = scale
                scaleY = scale
                alpha = 1f - TabRecedeAlpha * recede
                // 浮起时裁成胶囊，长按的矩形水波纹也跟着变成胶囊
                shape = liftShape
                clip = dragging || lift > 0f
            }
            .drawBehind {
                // 被拖的标签垫一块胶囊底：Material 标签本身没有底色，Clean 胶囊是半透明的
                // 拿起时底色直接不透明，否则第一帧会透出下面邻居的文字；只在落下时淡出
                val pillAlpha = if (dragging) 1f else lift
                if (pillAlpha > 0f) drawRect(liftColor.copy(alpha = liftColor.alpha * pillAlpha))
            }
            .pointerInput(state, key) {
                fun drop() {
                    if (state.draggingKey != key) return
                    val releaseOffset = state.dragLeft() - placedLeft
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        settleOffset.snapTo(releaseOffset)
                        settleOffset.animateTo(0f, NeriMotion.smooth())
                    }
                    state.end()
                }
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        context.performHapticFeedback(HapticFeedbackEffect.Click)
                        state.start(key)
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        if (state.dragBy(amount.x)) context.performHapticFeedback(HapticFeedbackEffect.Tick)
                    },
                    onDragEnd = ::drop,
                    onDragCancel = ::drop
                )
            }
    ) {
        content(
            Modifier.semantics {
                customActions = listOf(
                    CustomAccessibilityAction(state.moveEarlierLabel) { state.moveBy(key, -1) },
                    CustomAccessibilityAction(state.moveLaterLabel) { state.moveBy(key, 1) }
                )
            }
        )
    }
}

/** 上下各缩进 [inset] 的胶囊，Material 标签行很高，整行高度的胶囊会显得笨重。 */
private class InsetPillShape(private val inset: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val insetPx = with(density) { inset.toPx() }.coerceAtMost(size.height / 4f)
        val radius = size.height / 2f - insetPx
        return Outline.Rounded(
            RoundRect(0f, insetPx, size.width, size.height - insetPx, CornerRadius(radius))
        )
    }
}
