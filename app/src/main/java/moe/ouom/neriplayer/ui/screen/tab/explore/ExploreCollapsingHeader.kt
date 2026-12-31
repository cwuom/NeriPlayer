package moe.ouom.neriplayer.ui.screen.tab.explore

import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryPullGate

/**
 * Header block that scrolls away with the result lists: it collapses before the list moves on
 * the way up, and only comes back once the list has returned to its top, so the header and the
 * list read as one continuous page with no snapping.
 */
private val MinimumListHeight = 56.dp
private val DraggedHeaderHeight = 48.dp

@Stable
internal class ExploreCollapsingHeaderState {
    private var measuredHeightPx by mutableIntStateOf(0)
    var heightPx: Int
        get() = measuredHeightPx
        internal set(value) {
            measuredHeightPx = value
            offsetPx = offsetPx.coerceIn(-value.toFloat(), 0f)
        }
    var offsetPx by mutableFloatStateOf(0f)
        private set

    fun expand() {
        offsetPx = 0f
    }

    private fun consume(delta: Float): Float {
        val previous = offsetPx
        offsetPx = (previous + delta).coerceIn(-heightPx.toFloat(), 0f)
        if (offsetPx != previous) draggedDirectly = false
        return offsetPx - previous
    }

    /** 放不下、被裁掉一截时为 true，这时可以直接拖动头部看到下面的部分 */
    var clipped by mutableStateOf(false)
        private set
    internal val dragState = DraggableState(::drag)
    private var keptPx = 0
    private var draggedDirectly = false

    // 没有搜索结果时列表不能滑动，所以拖到底也要留一截头部，否则就再也拉不回来
    private val lowestDraggedOffset get() = (keptPx - heightPx).coerceAtMost(0).toFloat()

    private fun drag(delta: Float) {
        offsetPx = (offsetPx + delta).coerceIn(minOf(offsetPx, lowestDraggedOffset), 0f)
        draggedDirectly = true
    }

    internal fun onMeasured(contentPx: Int, limitPx: Int, minimumKeptPx: Int) {
        if (heightPx != contentPx) heightPx = contentPx
        val nowClipped = contentPx > limitPx
        if (clipped != nowClipped) clipped = nowClipped
        keptPx = minOf(limitPx, minimumKeptPx)
        // 直接拖出来的位置不会随列表滑回来：内容变短要跟着收回，放得下以后要自己展开
        if (draggedDirectly) offsetPx = if (nowClipped) offsetPx.coerceAtLeast(lowestDraggedOffset) else 0f
    }

    /** 列表正被下拉刷新时，往回推是要取消刷新，头部不能抢走 */
    val pullGate = LibraryPullGate()

    val connection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
            if (available.y < 0f && !pullGate.pulling) Offset(0f, consume(available.y)) else Offset.Zero

        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource
        ): Offset = if (available.y > 0f) Offset(0f, consume(available.y)) else Offset.Zero
    }
}

@Composable
internal fun rememberExploreCollapsingHeaderState(): ExploreCollapsingHeaderState =
    remember { ExploreCollapsingHeaderState() }

/** [bottomInset] 是列表底部被迷你播放器盖住的高度，这一段按不到 */
internal fun Modifier.exploreCollapsingHeader(state: ExploreCollapsingHeaderState, bottomInset: Dp = 0.dp): Modifier =
    clipToBounds().draggable(state.dragState, Orientation.Vertical, state.clipped).layout { measurable, constraints ->
        val placeable = measurable.measure(
            constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
        )
        // 极矮的窗口放不下时只裁掉下面：报出超过上限的高度，父布局会把它居中，向上盖住搜索框
        // 头部靠列表的滑动收起，所以要给列表留一截能按住的高度，再矮就各占一半
        val limit = if (constraints.hasBoundedHeight) {
            val reachable = (constraints.maxHeight - bottomInset.roundToPx()).coerceAtLeast(0)
            (reachable - MinimumListHeight.roundToPx()).coerceAtLeast(reachable / 2)
        } else {
            Constraints.Infinity
        }
        state.onMeasured(placeable.height, limit, DraggedHeaderHeight.roundToPx())
        val offset = state.offsetPx.roundToInt().coerceIn(-placeable.height, 0)
        layout(placeable.width, constraints.constrainHeight((placeable.height + offset).coerceAtMost(limit))) {
            placeable.placeRelativeWithLayer(0, offset) {
                // 被裁掉的头部要拖上来才看得到下半截，这时不能边拖边变淡
                alpha = if (placeable.height == 0 || state.clipped) 1f else {
                    (1f + offset / (placeable.height * 0.7f)).coerceIn(0f, 1f)
                }
            }
        }
    }
