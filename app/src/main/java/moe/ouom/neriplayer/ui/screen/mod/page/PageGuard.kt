package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import moe.ouom.neriplayer.mod.crash.ModCrashWatch
import moe.ouom.neriplayer.mod.crash.ModWork

/**
 * 画模组内容的地方最外面的一层。显示期间记着是谁的，量和画的时候抛出的异常从这里经过时也记一笔
 *
 * 只记录，不吞掉：布局量到一半就停下，之后整个界面的状态都是乱的
 */
internal fun Modifier.modContent(modId: String): Modifier = this then ModContentElement(modId)

private data class ModContentElement(val modId: String) : ModifierNodeElement<ModContentNode>() {
    override fun create() = ModContentNode(modId)
    override fun update(node: ModContentNode) = node.show(modId)
    override fun InspectorInfo.inspectableProperties() {
        name = "modContent"
        properties["modId"] = modId
    }
}

private class ModContentNode(private var modId: String) : Modifier.Node(), LayoutModifierNode, DrawModifierNode {
    override fun onAttach() = ModCrashWatch.enter(ModWork.View, modId)

    override fun onDetach() = ModCrashWatch.leave(ModWork.View, modId)

    fun show(next: String) {
        if (isAttached) onDetach()
        modId = next
        if (isAttached) onAttach()
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = watched { measurable.measure(constraints) }
        return layout(placeable.width, placeable.height) { watched { placeable.place(0, 0) } }
    }

    override fun ContentDrawScope.draw() = watched { drawContent() }

    private inline fun <T> watched(action: () -> T): T = try {
        action()
    } catch (error: Throwable) {
        ModCrashWatch.passing(modId, error)
        throw error
    }
}
