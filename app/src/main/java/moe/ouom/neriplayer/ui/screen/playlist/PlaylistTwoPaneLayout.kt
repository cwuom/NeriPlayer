package moe.ouom.neriplayer.ui.screen.playlist

import android.content.res.Configuration
import android.util.DisplayMetrics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import moe.ouom.neriplayer.ui.component.playlist.selection.holdsSelectionTray
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.AppNavigationRailWidth
import moe.ouom.neriplayer.ui.navigation.shouldUseAppNavigationRail
import moe.ouom.neriplayer.ui.util.ResizeWindowForImeEffect
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import kotlin.math.roundToInt

/** 头部放在平板侧栏里时按手机尺寸排版, 不走宽屏横排 */
internal val LocalPlaylistHeroInPane = staticCompositionLocalOf { false }

/** 只验证单列头部行为的场景可以关掉两栏 */
internal val LocalPlaylistTwoPaneAllowed = staticCompositionLocalOf { true }

internal val PlaylistPaneWidth = 380.dp
internal const val PlaylistPaneCardTag = "playlist-pane-card"

/** 侧栏卡片内容宽度: 侧栏减去两侧外边距和头部左右内边距 */
internal val PlaylistPaneCoverSize = 316.dp
private const val PlaylistPaneCoverMaxHeightFraction = 0.4f
private val PlaylistPaneCoverMinSize = 120.dp

/** 侧栏卡片里除封面以外的高度: 四周留白, 一行标题, 信息胶囊和操作按钮 */
private val PlaylistPaneBesideCoverHeight = 204.dp

/** 侧栏封面边长, 由 [PlaylistTwoPaneBody] 按侧栏剩下的高度给出 */
internal val LocalPlaylistPaneCoverSize = compositionLocalOf { PlaylistPaneCoverSize }

private val PlaylistPaneTopPadding = 8.dp
private const val PlaylistTwoPaneMinWidthDp = 840

/** 横屏平板才拆成两栏; 竖屏平板宽度够但高度更富余, 仍用单列让列表多露几行 */
@Composable
internal fun rememberPlaylistTwoPaneLayout(): Boolean {
    val page = playlistPageSize(LocalConfiguration.current, LocalDensity.current.density)
    return LocalPlaylistTwoPaneAllowed.current && isPlaylistTwoPaneWindow(page)
}

/**
 * 歌单页在布局里的大小；平板左边有导航侧栏，拿不到整个窗口的宽度
 *
 * 应用内的界面缩放改的是 [layoutDensity]，系统报告的窗口尺寸不跟着变，要换算过来
 */
internal fun playlistPageSize(configuration: Configuration, layoutDensity: Float): DpSize {
    val uiScale = layoutDensity * DisplayMetrics.DENSITY_DEFAULT / configuration.densityDpi
    val width = configuration.screenWidthDp.dp / uiScale
    val height = configuration.screenHeightDp.dp / uiScale
    val hasRail = shouldUseAppNavigationRail(
        smallestScreenWidthDp = configuration.smallestScreenWidthDp,
        availableWidth = width,
        uiMode = configuration.uiMode,
        availableHeight = height
    )
    return DpSize(if (hasRail) width - AppNavigationRailWidth else width, height)
}

internal fun isPlaylistTwoPaneWindow(size: DpSize): Boolean =
    isPlaylistTwoPaneWindow(size.width.value.roundToInt(), size.height.value.roundToInt())

internal fun isPlaylistTwoPaneWindow(widthDp: Int, heightDp: Int): Boolean =
    widthDp >= PlaylistTwoPaneMinWidthDp && widthDp > heightDp

/** 车机和矮横屏上顶栏, 播放条占掉的高度多, 封面让一让, 一打开就能看到完整的播放按钮 */
internal fun playlistPaneCoverSize(windowHeight: Dp, paneHeight: Dp): Dp = PlaylistPaneCoverSize
    .coerceAtMost(windowHeight * PlaylistPaneCoverMaxHeightFraction)
    .coerceAtMost(paneHeight - PlaylistPaneBesideCoverHeight)
    .coerceAtLeast(PlaylistPaneCoverMinSize)

/** 侧栏见过的最大高度: 键盘弹出时侧栏变矮, 封面不跟着缩放 */
private class PlaylistPaneHeight {
    private var tallest = 0.dp

    fun settle(height: Dp): Dp = max(tallest, height).also { tallest = it }
}

/**
 * 横屏平板: 左侧固定一张卡片放封面, 标题和播放操作, 右侧整列只滚歌曲;
 * 其余尺寸直接显示 [list], 头部和操作区仍作为列表首项
 */
@Composable
internal fun PlaylistTwoPaneBody(
    twoPane: Boolean,
    modifier: Modifier = Modifier,
    pane: @Composable ColumnScope.() -> Unit,
    list: @Composable BoxScope.() -> Unit
) {
    // 侧栏搜索框在屏幕下半部, 窗口平移会把顶栏和列表推出屏幕; 改为按 IME inset 布局, 导航宿主统一让出键盘高度
    ResizeWindowForImeEffect(enabled = twoPane)
    if (!twoPane) {
        Box(modifier) { list() }
        return
    }
    val shape = if (NeriDesign.isClean) NeriDesign.tokens.groupShape else neriRoundedShape(28.dp)
    Row(modifier) {
        PlaylistPane(shape, pane)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .holdsSelectionTray()
        ) {
            list()
        }
    }
}

@Composable
private fun PlaylistPane(shape: Shape, content: @Composable ColumnScope.() -> Unit) {
    val configuration = LocalConfiguration.current
    val tallest = remember(configuration) { PlaylistPaneHeight() }
    val bottom = 16.dp + LocalMiniPlayerHeight.current
    BoxWithConstraints(
        Modifier
            .width(PlaylistPaneWidth)
            .fillMaxHeight()
    ) {
        val coverSize = playlistPaneCoverSize(
            windowHeight = configuration.screenHeightDp.dp,
            paneHeight = tallest.settle(maxHeight) - PlaylistPaneTopPadding - bottom
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 16.dp, top = PlaylistPaneTopPadding, end = 8.dp, bottom = bottom)
                // 横屏高度有限, 大字号时侧栏自己滚动, 不挤压封面和按钮
                .verticalScroll(rememberScrollState())
        ) {
            // 卡片按内容高度裁剪, 底部圆角落在操作区下沿而不是侧栏底部
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(PlaylistPaneCardTag)
                    .clip(shape)
            ) {
                CompositionLocalProvider(LocalPlaylistHeroInPane provides true, LocalPlaylistPaneCoverSize provides coverSize) {
                    content()
                }
            }
        }
    }
}

/** 两栏模式下列表首项的占位, 让第一首歌和侧栏卡片顶部对齐 */
@Composable
internal fun PlaylistTwoPaneListTopGap() {
    Spacer(Modifier.height(PlaylistPaneTopPadding))
}
