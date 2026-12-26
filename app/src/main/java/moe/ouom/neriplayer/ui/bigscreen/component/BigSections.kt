package moe.ouom.neriplayer.ui.bigscreen.component

import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.relocation.bringIntoView
import androidx.compose.ui.unit.toSize

/** 焦点落进哪一排，就把那一排从标题开始整个推到最上面，不会露出上一排的半截 */
internal class BigSectionSpec(private val topPx: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - topPx
}

/** 里面任何一个控件拿到焦点时，按整排的位置滚动 */
internal fun Modifier.bigScrollSection(): Modifier = this then BigScrollSectionElement

private data object BigScrollSectionElement : ModifierNodeElement<BigScrollSectionNode>() {
    override fun create() = BigScrollSectionNode()

    override fun update(node: BigScrollSectionNode) = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "bigScrollSection"
    }
}

private class BigScrollSectionNode : Modifier.Node(), BringIntoViewModifierNode {
    override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) {
        bringIntoView { if (isAttached) requireLayoutCoordinates().size.toSize().toRect() else null }
    }
}
