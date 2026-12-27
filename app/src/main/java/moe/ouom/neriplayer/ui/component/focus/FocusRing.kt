package moe.ouom.neriplayer.ui.component.focus

import android.view.ViewTreeObserver
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.LayoutCoordinates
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
    FocusAreaNode(), DrawModifierNode, BringIntoViewModifierNode {
    private val clip = FocusedItemClip()
    private var drawn: Rect? = null
    private var observer: ViewTreeObserver? = null
    private val beforeDraw = ViewTreeObserver.OnPreDrawListener {
        if (isAttached && bounds() != drawn) invalidateDraw()
        true
    }

    fun update(shown: Boolean, color: Color, halo: Color) {
        this.shown = shown
        this.color = color
        this.halo = halo
        if (isAttached) watch(shown)
    }

    override fun onAttach() = watch(shown)

    override fun onDetach() {
        watch(false)
        clip.forget()
        drawn = null
    }

    override fun onFocusEnteredOrLeft() {
        if (shown && isAttached) invalidateDraw()
    }

    override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) {
        if (shown) invalidateDraw()
        bringIntoView {
            val rect = boundsProvider()?.takeIf { isAttached && childCoordinates.isAttached } ?: return@bringIntoView null
            val here = requireLayoutCoordinates()
            Rect(here.localPositionOf(childCoordinates, rect.topLeft), here.localPositionOf(childCoordinates, rect.bottomRight))
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        drawn = bounds()
        drawn?.let { drawFocusRing(it, color, halo) }
    }

    private fun bounds(): Rect? {
        if (!shown || isTypingInView()) return null
        val rect = focused() ?: return null
        return clip.visiblePart(rect, requireLayoutCoordinates(), ::focusedItem)
    }

    /** 嵌在页面里的系统控件（例如代码编辑器）自己有光标，不用再套一圈 */
    private fun isTypingInView(): Boolean = requireView().let { view -> view.findFocus().let { it != null && it !== view } }

    private fun focusedItem(): LayoutCoordinates? =
        (requireView() as? RootForTest)?.semanticsOwner?.unmergedRootSemanticsNode?.findFocused()?.layoutInfo?.coordinates

    private fun watch(active: Boolean) {
        if (active == (observer != null)) return
        // 视图挂上窗口时会换一个观察者，原来的那个就失效了
        observer?.let { (if (it.isAlive) it else requireView().viewTreeObserver).removeOnPreDrawListener(beforeDraw) }
        observer = if (active) requireView().viewTreeObserver.also { it.addOnPreDrawListener(beforeDraw) } else null
    }
}

private fun SemanticsNode.findFocused(): SemanticsNode? =
    if (config.getOrNull(SemanticsProperties.Focused) == true) this else children.firstNotNullOfOrNull { it.findFocused() }

/**
 * 选中的那一项滚到列表边缘外面时，只留看得见的部分
 *
 * Compose 只给出它的整个位置，被外层遮掉多少要找到这一项自己再算。
 * 找一次要翻遍整个页面，所以记着上次找到的，换了一项才重新找
 */
private class FocusedItemClip {
    private var item: LayoutCoordinates? = null
    private var offset = Offset.Zero
    private var notFound: Rect? = null

    fun visiblePart(rect: Rect, inside: LayoutCoordinates, find: () -> LayoutCoordinates?): Rect? {
        if (rect == notFound) return rect
        val known = item?.takeIf { it.isAttached && (rect.topLeft - inside.boundsOf(it).topLeft).isNear(offset) }
        val current = known ?: find()?.takeIf { it.isAttached }.also { item = it }
        notFound = rect.takeIf { current == null }
        if (current == null) return rect
        val whole = inside.boundsOf(current)
        offset = rect.topLeft - whole.topLeft
        val visible = inside.localBoundingBoxOf(current, clipBounds = true)
        return Rect(
            left = if (visible.left > whole.left) maxOf(rect.left, visible.left) else rect.left,
            top = if (visible.top > whole.top) maxOf(rect.top, visible.top) else rect.top,
            right = if (visible.right < whole.right) minOf(rect.right, visible.right) else rect.right,
            bottom = if (visible.bottom < whole.bottom) minOf(rect.bottom, visible.bottom) else rect.bottom
        ).takeIf { it.width > 0f && it.height > 0f }
    }

    fun forget() {
        item = null
        notFound = null
    }

    private fun LayoutCoordinates.boundsOf(other: LayoutCoordinates): Rect = localBoundingBoxOf(other, clipBounds = false)

    private fun Offset.isNear(other: Offset): Boolean = abs(x - other.x) < 0.5f && abs(y - other.y) < 0.5f
}

/** 播放页固定深色，应用却可能是浅色主题；外面垫一圈底色，框在哪种背景上都看得清 */
private fun ContentDrawScope.drawFocusRing(bounds: Rect, color: Color, halo: Color) {
    val grown = bounds.inflate(RingOutset.toPx())
    val corner = CornerRadius(minOf(RingRadius.toPx(), grown.minDimension / 2))
    drawRoundRect(halo, grown.topLeft, grown.size, corner, Stroke(RingWidth.toPx() + HaloWidth.toPx() * 2))
    drawRoundRect(color, grown.topLeft, grown.size, corner, Stroke(RingWidth.toPx()))
}
