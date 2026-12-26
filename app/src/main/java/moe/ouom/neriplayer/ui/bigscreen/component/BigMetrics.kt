package moe.ouom.neriplayer.ui.bigscreen.component

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 电视和车机共用一套页面，留白和卡片大小由各自的外框给。[touch] 为真时主要靠手点，按钮和进度条做得更好按 */
@Immutable
internal data class BigSpace(val edge: Dp = 48.dp, val top: Dp = 8.dp, val cardWidth: Dp = 156.dp, val touch: Boolean = false)

internal val LocalBigSpace = staticCompositionLocalOf { BigSpace() }

internal object BigMetrics {
    val edge: Dp @Composable @ReadOnlyComposable get() = LocalBigSpace.current.edge
    val top: Dp @Composable @ReadOnlyComposable get() = LocalBigSpace.current.top
    val cardWidth: Dp @Composable @ReadOnlyComposable get() = LocalBigSpace.current.cardWidth
    val cardShape = RoundedCornerShape(16.dp)
    val rowShape = RoundedCornerShape(14.dp)
    val coverShape = RoundedCornerShape(12.dp)
}
