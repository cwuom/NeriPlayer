package moe.ouom.neriplayer.ui.tv.shell

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import moe.ouom.neriplayer.ui.bigscreen.component.BigKeySoundHost
import moe.ouom.neriplayer.ui.bigscreen.component.BigKeyboardHost
import moe.ouom.neriplayer.ui.bigscreen.component.BigPivotSpec
import moe.ouom.neriplayer.ui.bigscreen.component.BigSpace
import moe.ouom.neriplayer.ui.bigscreen.component.LocalBigSpace

/** 电视界面统一按 540dp 高来画，不管电视上报的是什么密度，看到的大小都一样 */
internal const val TvCanvasHeightDp = 540f

/** 4:3 的投影仪和竖着挂的屏幕按宽度算，横向至少留这么宽 */
internal const val TvCanvasMinWidthDp = 720f

/** 电视边缘可能被裁掉，内容离屏幕边至少留 5% */
internal val TvScreenSpace = BigSpace(edge = 48.dp, top = 8.dp, cardWidth = 156.dp, touch = false)

/** 统一大小、统一深色，并让列表按电视的习惯滚动 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TvCanvas(content: @Composable BoxScope.() -> Unit) {
    val window = LocalWindowInfo.current.containerSize
    val base = LocalDensity.current
    TvHideSystemBars()
    CompositionLocalProvider(
        LocalBigSpace provides TvScreenSpace,
        LocalDensity provides remember(window, base) { tvDensity(window.width, window.height, base) },
        LocalBringIntoViewSpec provides BigPivotSpec,
        LocalContentColor provides MaterialTheme.colorScheme.onSurface
    ) {
        val scheme = MaterialTheme.colorScheme
        val glow = Brush.radialGradient(listOf(scheme.primary.copy(alpha = 0.13f), Color.Transparent), center = Offset.Zero, radius = maxOf(window.height * 1.2f, 1f))
        BigKeyboardHost {
            BigKeySoundHost { Box(Modifier.fillMaxSize().background(scheme.background).background(glow), content = content) }
        }
    }
}

/** 窗口大小取不到时（预览、测试）保持原来的密度 */
internal fun tvDensity(widthPx: Int, heightPx: Int, base: Density): Density =
    if (widthPx <= 0 || heightPx <= 0) base
    else Density(minOf(heightPx / TvCanvasHeightDp, widthPx / TvCanvasMinWidthDp), 1f)

/** 不少盒子跑的是手机或平板的系统，会带着状态栏和导航栏 */
@Composable
private fun TvHideSystemBars() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
    }
}
