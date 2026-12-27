package moe.ouom.neriplayer.ui.component.focus

import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusTargetModifierNode
import androidx.compose.ui.focus.Focusability
import androidx.compose.ui.focus.getFocusedRect
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.InspectorInfo

/**
 * 能看到的一块区域，随时可以问里面选中的那一项在哪里
 *
 * 选中项移动或跟着列表滚动时 Compose 不会通知外面，所以要用的时候再问
 */
internal class FocusArea {
    var node: FocusAreaNode? = null

    val height: Int get() = node?.takeIf { it.isAttached }?.requireLayoutCoordinates()?.size?.height ?: 0

    /** 按这块区域自己的坐标算，滚到外面的部分也算在内 */
    fun focused(): Rect? = node?.focused()
}

internal fun Modifier.focusArea(area: FocusArea): Modifier = this then FocusAreaElement(area)

private data class FocusAreaElement(val area: FocusArea) : ModifierNodeElement<TrackedFocusAreaNode>() {
    override fun create() = TrackedFocusAreaNode(area)

    override fun update(node: TrackedFocusAreaNode) = node.track(area)

    override fun InspectorInfo.inspectableProperties() {
        name = "focusArea"
    }
}

private class TrackedFocusAreaNode(private var area: FocusArea) : FocusAreaNode() {
    override fun onAttach() {
        area.node = this
    }

    override fun onDetach() = release()

    fun track(next: FocusArea) {
        release()
        area = next
        next.node = this
    }

    private fun release() {
        if (area.node === this) area.node = null
    }
}

/** 自己接不住焦点，只是把里面的控件归成一组，才问得到选中的是哪一项 */
internal abstract class FocusAreaNode : DelegatingNode() {
    private val group = delegate(FocusTargetModifierNode(Focusability.Never) { _, _ -> onFocusEnteredOrLeft() })

    protected open fun onFocusEnteredOrLeft() = Unit

    fun focused(): Rect? = group.getFocusedRect()
}
