package moe.ouom.neriplayer.ui.component.focus

import androidx.compose.foundation.onFocusedBoundsChanged
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp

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
internal fun Modifier.focusRing(): Modifier {
    val keyboard = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val host = remember { FocusRingState() }
    val color = MaterialTheme.colorScheme.primary
    val halo = MaterialTheme.colorScheme.surface
    return onGloballyPositioned { host.container = it }
        .onFocusedBoundsChanged { host.target = it }
        .drawWithContent {
            drawContent()
            if (keyboard) host.bounds()?.let { drawFocusRing(it, color, halo) }
        }
}

private class FocusRingState {
    var container: LayoutCoordinates? = null
    /** 列表滚动时回调给的还是同一个对象，也要当作变了，焦点框才会跟着走 */
    var target by mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy())

    fun bounds(): Rect? {
        val inside = target?.takeIf { it.isAttached } ?: return null
        val outside = container?.takeIf { it.isAttached } ?: return null
        return outside.localBoundingBoxOf(inside, clipBounds = true).takeIf { it.width > 0f && it.height > 0f }
    }
}

/** 播放页固定深色，应用却可能是浅色主题；外面垫一圈底色，框在哪种背景上都看得清 */
private fun ContentDrawScope.drawFocusRing(bounds: Rect, color: Color, halo: Color) {
    val grown = bounds.inflate(RingOutset.toPx())
    val corner = CornerRadius(minOf(RingRadius.toPx(), grown.minDimension / 2))
    drawRoundRect(halo, grown.topLeft, grown.size, corner, Stroke(RingWidth.toPx() + HaloWidth.toPx() * 2))
    drawRoundRect(color, grown.topLeft, grown.size, corner, Stroke(RingWidth.toPx()))
}
