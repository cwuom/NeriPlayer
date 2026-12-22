package moe.ouom.neriplayer.ui.navigation

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect

internal data class AppDragBounds(
    val miniPlayer: Rect?,
    val bottomTabBar: Rect?
)

@Stable
internal class AppDragBoundsOwner {
    private var measuredMiniPlayerBounds by mutableStateOf<Rect?>(null)
    private var measuredTabBarBounds by mutableStateOf<Rect?>(null)

    fun updateMiniPlayerBounds(bounds: Rect) {
        measuredMiniPlayerBounds = bounds
    }

    fun updateTabBarBounds(bounds: Rect) {
        measuredTabBarBounds = bounds
    }

    fun visibleBounds(hasSong: Boolean, showNowPlaying: Boolean): AppDragBounds = AppDragBounds(
        miniPlayer = if (hasSong && !showNowPlaying) measuredMiniPlayerBounds?.takeUnless { it.isEmpty } else null,
        bottomTabBar = if (!showNowPlaying) measuredTabBarBounds?.takeUnless { it.isEmpty } else null
    )
}

internal fun resolveBottomTabDragBounds(
    bounds: Rect,
    leftInset: Int,
    rightInset: Int,
    bottomInset: Int
): Rect {
    val left = bounds.left + leftInset
    return bounds.copy(
        left = left,
        right = (bounds.right - rightInset).coerceAtLeast(left),
        bottom = (bounds.bottom - bottomInset).coerceAtLeast(bounds.top)
    )
}
