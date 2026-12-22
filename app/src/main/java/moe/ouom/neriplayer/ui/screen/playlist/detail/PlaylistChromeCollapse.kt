package moe.ouom.neriplayer.ui.screen.playlist.detail

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import moe.ouom.neriplayer.ui.screen.playlist.interpolatePlaylistColor
import moe.ouom.neriplayer.ui.screen.playlist.playlistModernCollapsedTopBarContentColor
import moe.ouom.neriplayer.ui.screen.playlist.rememberPlaylistChromeCollapseProgress
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistEasedProgress
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistHeaderSearchAlpha
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistSelectionTopBarColor
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistSelectionTopBarContentColor
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistSolidTopBarContentColor
import moe.ouom.neriplayer.ui.screen.playlist.resolvePlaylistTranslucentTopBarColor

/**
 * 头部随列表折叠时顶栏的颜色
 *
 * 折叠进度每一帧都变，所以只在顶栏自己的组合范围里读取这些属性，整页和歌曲列表不跟着逐帧重组
 */
@Stable
internal class PlaylistChromeCollapse(
    private val progress: State<Float>,
    private val twoPane: Boolean,
    private val playlistColor: Color,
    private val collapsedContentColor: Color
) {
    val visualProgress: Float get() = resolvePlaylistEasedProgress(progress.value)

    val topBarColor: Color get() = resolvePlaylistTranslucentTopBarColor(playlistColor, visualProgress)

    val topBarContentColor: Color
        get() = interpolatePlaylistColor(
            resolvePlaylistSolidTopBarContentColor(playlistColor), collapsedContentColor, visualProgress
        )

    val selectionTopBarColor: Color get() = resolvePlaylistSelectionTopBarColor(playlistColor, progress.value)

    val selectionTopBarContentColor: Color
        get() = resolvePlaylistSelectionTopBarContentColor(playlistColor, collapsedContentColor, progress.value)

    /** 没有打开搜索时结果恒为零，不去读取折叠进度 */
    fun headerSearchAlpha(searchVisibilityProgress: Float): Float = when {
        searchVisibilityProgress <= 0f -> 0f
        else -> resolvePlaylistHeaderSearchAlpha(searchVisibilityProgress, if (twoPane) 0f else progress.value)
    }
}

@Composable
internal fun rememberPlaylistChromeCollapse(
    listState: LazyListState,
    heroHeight: Dp,
    twoPane: Boolean,
    playlistColor: Color
): PlaylistChromeCollapse {
    val progress = rememberPlaylistChromeCollapseProgress(listState, heroHeight, twoPane)
    val collapsedContentColor = playlistModernCollapsedTopBarContentColor()
    return remember(progress, twoPane, playlistColor, collapsedContentColor) {
        PlaylistChromeCollapse(progress, twoPane, playlistColor, collapsedContentColor)
    }
}
