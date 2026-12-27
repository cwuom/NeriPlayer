package moe.ouom.neriplayer.ui.component.focus

import android.graphics.Rect as PixelRect
import android.view.View
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates

/**
 * 选中的那一项在 [inside] 里的位置，滚到外面的部分也算在内。只在确定有东西选中时问
 *
 * Compose 不再通知选中项在哪里，只能要用的时候问。直接问视图，不在界面里多放一层焦点分组，
 * 否则方向键会先在分组之间挑，停的地方就变了
 */
internal fun View.focusedBoundsIn(inside: LayoutCoordinates): Rect {
    val bounds = PixelRect().also(::getFocusedRect)
    val root = inside.findRootCoordinates()
    return Rect(
        inside.localPositionOf(root, Offset(bounds.left.toFloat(), bounds.top.toFloat())),
        inside.localPositionOf(root, Offset(bounds.right.toFloat(), bounds.bottom.toFloat()))
    )
}
