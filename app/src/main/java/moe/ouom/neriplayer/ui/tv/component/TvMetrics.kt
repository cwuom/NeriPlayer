package moe.ouom.neriplayer.ui.tv.component

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 电视界面统一按 540dp 高来画，不管电视上报的是什么密度，看到的大小都一样 */
internal const val TvCanvasHeightDp = 540f

/** 4:3 的投影仪和竖着挂的屏幕按宽度算，横向至少留这么宽 */
internal const val TvCanvasMinWidthDp = 720f

/** 电视和车机共用一套页面，留白和卡片大小各用各的 */
@Immutable
internal data class TvSpace(val edge: Dp, val top: Dp, val cardWidth: Dp, val touch: Boolean)

/** 电视边缘可能被裁掉，内容离屏幕边至少留 5% */
internal val TvScreenSpace = TvSpace(edge = 48.dp, top = 8.dp, cardWidth = 156.dp, touch = false)

internal val LocalTvSpace = staticCompositionLocalOf { TvScreenSpace }

internal object TvMetrics {
    val edge: Dp @Composable @ReadOnlyComposable get() = LocalTvSpace.current.edge
    val top: Dp @Composable @ReadOnlyComposable get() = LocalTvSpace.current.top
    val cardWidth: Dp @Composable @ReadOnlyComposable get() = LocalTvSpace.current.cardWidth
    val cardShape = RoundedCornerShape(16.dp)
    val rowShape = RoundedCornerShape(14.dp)
    val coverShape = RoundedCornerShape(12.dp)
}

/** 窗口大小取不到时（预览、测试）保持原来的密度 */
internal fun tvDensity(widthPx: Int, heightPx: Int, base: Density): Density =
    if (widthPx <= 0 || heightPx <= 0) base
    else Density(minOf(heightPx / TvCanvasHeightDp, widthPx / TvCanvasMinWidthDp), 1f)
