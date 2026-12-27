package moe.ouom.neriplayer.ui.component.focus

import android.view.View
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.node.requireView
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.relocation.bringIntoView
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import kotlin.math.abs

private val RingWidth = 3.dp
private val RingOutset = 2.dp
private val HaloWidth = 1.5.dp
private val RingRadius = 12.dp

/**
 * 给触屏界面补上焦点框
 *
 * 界面里的控件本来是给手指用的，用遥控器、车机旋钮或键盘操作时看不出停在哪里。
 * 手指点一下就收起来
 */
@Composable
internal fun Modifier.focusRing(): Modifier = this then FocusRingElement(
    shown = LocalInputModeManager.current.inputMode == InputMode.Keyboard,
    color = MaterialTheme.colorScheme.primary,
    halo = MaterialTheme.colorScheme.surface
)

private data class FocusRingElement(val shown: Boolean, val color: Color, val halo: Color) : ModifierNodeElement<FocusRingNode>() {
    override fun create() = FocusRingNode(shown, color, halo)

    override fun update(node: FocusRingNode) = node.update(shown, color, halo)

    override fun InspectorInfo.inspectableProperties() {
        name = "focusRing"
    }
}

/**
 * 每次画面更新前看一眼选中的那一项还在不在原处，换了地方才重画，焦点框就能跟着列表滚动
 *
 * 选中项换了但画面没有任何变化时，靠它请求“滚到能看见的地方”得知
 */
private class FocusRingNode(private var shown: Boolean, private var color: Color, private var halo: Color) :
    Modifier.Node(), DrawModifierNode, FocusEventModifierNode, BringIntoViewModifierNode {
    private val clip = FocusedItemClip()
    private var hasFocus = false
    private var ring: Rect? = null
    private var watch: FrameWatch? = null

    fun update(shown: Boolean, color: Color, halo: Color) {
        this.shown = shown
        this.color = color
        this.halo = halo
        if (isAttached) watchFrames(shown)
    }

    override fun onAttach() = watchFrames(shown)

    override fun onDetach() = watchFrames(false)

    override fun onFocusEvent(focusState: FocusState) {
        hasFocus = focusState.hasFocus
        if (shown && isAttached) invalidateDraw()
    }

    override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) {
        if (shown) invalidateDraw()
        fun target() = boundsProvider()?.takeIf { isAttached && childCoordinates.isAttached }?.let { rect ->
            val here = requireLayoutCoordinates()
            Rect(here.localPositionOf(childCoordinates, rect.topLeft), here.localPositionOf(childCoordinates, rect.bottomRight))
        }
        // 要滚过去的那一项中途没了，就停在它最后的位置：这里交出空值会被当成整块区域都要露出来
        var last = target() ?: return
        bringIntoView { target()?.also { last = it } ?: last }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        ring = bounds()
        ring?.let { drawFocusRing(it, color, halo) }
    }

    /** 请求过一次就记下，所在的页面暂时没有显示时不会一直催着重画 */
    private fun redrawIfMoved() {
        if (!isAttached) return
        val now = bounds()
        if (now == ring) return
        ring = now
        invalidateDraw()
    }

    private fun bounds(): Rect? {
        val view = requireView()
        if (!shown || !hasFocus || view.isTypingInside()) return clip.forget()
        val here = requireLayoutCoordinates()
        return clip.visiblePart(view.focusedBoundsIn(here), here) { (view as? RootForTest)?.focusedItem() }
    }

    private fun watchFrames(active: Boolean) {
        if (active == (watch != null)) return
        watch?.stop()
        watch = if (active) FrameWatch(requireView(), ::redrawIfMoved).also(FrameWatch::start) else null
        if (!active) ring = clip.forget()
    }
}

/** 嵌在页面里的系统控件（例如代码编辑器）自己有光标，不用再套一圈 */
private fun View.isTypingInside(): Boolean = findFocus().let { it != null && it !== this }

private fun RootForTest.focusedItem(): LayoutInfo? = semanticsOwner.unmergedRootSemanticsNode.findFocused()?.layoutInfo

private fun SemanticsNode.findFocused(): SemanticsNode? =
    if (config.getOrNull(SemanticsProperties.Focused) == true) this else children.firstNotNullOfOrNull { it.findFocused() }

/**
 * 选中的那一项滚到列表边缘外面时，只留看得见的部分
 *
 * 视图只给出它的整个位置，被外层遮掉多少要找到这一项自己再算。
 * 找一次要翻遍整个页面，所以记着上次找到的，换了一项才重新找
 */
private class FocusedItemClip {
    private var item: LayoutCoordinates? = null
    private var notFound: Rect? = null

    fun visiblePart(rect: Rect, inside: LayoutCoordinates, find: () -> LayoutInfo?): Rect? {
        if (rect == notFound) return rect
        fun LayoutCoordinates.isTarget() = isAttached && inside.localBoundingBoxOf(this, clipBounds = false).isNear(rect)
        // 同一项从外到内有好几层，边距有的在里有的在外，要用和选中范围一样大的那一层
        val found = item?.takeIf { it.isTarget() }
            ?: find()?.run { getModifierInfo().map { it.coordinates }.firstOrNull { it.isTarget() } ?: coordinates.takeIf { it.isTarget() } }
        item = found
        notFound = rect.takeIf { found == null }
        return if (found == null) rect else inside.localBoundingBoxOf(found, clipBounds = true).takeIf { it.width > 0f && it.height > 0f }
    }

    /** 收起焦点框以后不再留着那一项，它所在的页面才能释放 */
    fun forget(): Rect? {
        item = null
        notFound = null
        return null
    }

    private fun Rect.isNear(other: Rect): Boolean =
        abs(left - other.left) <= 1f && abs(top - other.top) <= 1f && abs(right - other.right) <= 1f && abs(bottom - other.bottom) <= 1f
}

/** 播放页固定深色，应用却可能是浅色主题；外面垫一圈底色，框在哪种背景上都看得清 */
private fun ContentDrawScope.drawFocusRing(bounds: Rect, color: Color, halo: Color) {
    val grown = bounds.inflate(RingOutset.toPx())
    val corner = CornerRadius(minOf(RingRadius.toPx(), grown.minDimension / 2))
    drawRoundRect(halo, grown.topLeft, grown.size, corner, Stroke(RingWidth.toPx() + HaloWidth.toPx() * 2))
    drawRoundRect(color, grown.topLeft, grown.size, corner, Stroke(RingWidth.toPx()))
}
