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
    val density = LocalDensity.current
    val laidOut = rememberLaidOutWindowSize()
    val windowInfo = remember(base, density, laidOut) {
        if (laidOut == IntSize.Zero) base
        else LaidOutWindowInfo(base, laidOut, with(density) { laidOut.toSize().toDpSize() })
    }
    CompositionLocalProvider(LocalWindowInfo provides windowInfo, content = content)
}

@Composable
private fun rememberLaidOutWindowSize(): IntSize {
    val view = LocalView.current
    var size by remember(view) { mutableStateOf(IntSize.Zero) }
    DisposableEffect(view) {
        val root = view.rootView
        val listener = View.OnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            size = IntSize(right - left, bottom - top)
        }
        size = IntSize(root.width, root.height)
        root.addOnLayoutChangeListener(listener)
        onDispose { root.removeOnLayoutChangeListener(listener) }
    }
    return size
}

private class LaidOutWindowInfo(
    base: WindowInfo,
    override val containerSize: IntSize,
    override val containerDpSize: DpSize
) : WindowInfo by base
