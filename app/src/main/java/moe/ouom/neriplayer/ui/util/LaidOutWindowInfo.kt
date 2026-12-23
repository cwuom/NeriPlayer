package moe.ouom.neriplayer.ui.util

import android.os.Build
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize

/**
 * 安卓 13 以前，Compose 在收到转屏通知后的下一次布局刷新窗口尺寸，且只刷新一次；
 * 这次布局若早于页面真正转过去，尺寸会一直停在转屏前。改用窗口实际布局出来的大小
 */
@Composable
internal fun ProvideLaidOutWindowInfo(content: @Composable () -> Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        content()
        return
    }
    val base = LocalWindowInfo.current
    val view = LocalView.current
    val windowInfo = remember(base, view) { LaidOutWindowInfo(base) }
    windowInfo.density = LocalDensity.current
    DisposableEffect(windowInfo) {
        val root = view.rootView
        val listener = View.OnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            windowInfo.laidOut = IntSize(right - left, bottom - top)
        }
        windowInfo.laidOut = IntSize(root.width, root.height)
        root.addOnLayoutChangeListener(listener)
        onDispose { root.removeOnLayoutChangeListener(listener) }
    }
    CompositionLocalProvider(LocalWindowInfo provides windowInfo, content = content)
}

/** 尺寸放在状态里：换掉整个实例的话，拖动分屏边界时每一步都会让全部界面重组 */
private class LaidOutWindowInfo(private val base: WindowInfo) : WindowInfo by base {
    var laidOut by mutableStateOf(IntSize.Zero)
    var density by mutableStateOf(Density(1f))

    override val containerSize: IntSize
        get() = laidOut.takeIf { it != IntSize.Zero } ?: base.containerSize
    override val containerDpSize: DpSize
        get() = if (laidOut == IntSize.Zero) base.containerDpSize else with(density) { laidOut.toSize().toDpSize() }
}
