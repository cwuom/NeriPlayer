package moe.ouom.neriplayer.ui.util

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.layout.DisplayFeature
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** 折痕在窗口里的上下沿, 单位像素; 屏幕没有真实铰链间隙时两者相等 */
internal data class TabletopHinge(val topPx: Int, val bottomPx: Int)

/** 只认横向折痕的半折叠姿态, 完全展开或折痕竖直时内容仍按整块屏幕排布 */
internal fun resolveTabletopHinge(features: List<DisplayFeature>): TabletopHinge? =
    features.filterIsInstance<FoldingFeature>()
        .firstOrNull {
            it.state == FoldingFeature.State.HALF_OPENED &&
                it.orientation == FoldingFeature.Orientation.HORIZONTAL
        }
        ?.let { TabletopHinge(it.bounds.top, it.bounds.bottom) }

@Composable
internal fun rememberTabletopHinge(): TabletopHinge? {
    val activity = LocalActivity.current ?: return null
    val hinges = remember(activity) {
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity)
            .map { resolveTabletopHinge(it.displayFeatures) }
            .distinctUntilChanged()
    }
    val hinge by hinges.collectAsStateWithLifecycle(initialValue = null)
    return hinge
}
