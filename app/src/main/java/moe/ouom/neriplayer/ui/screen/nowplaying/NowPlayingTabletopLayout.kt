package moe.ouom.neriplayer.ui.screen.nowplaying

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.util.TabletopHinge
import moe.ouom.neriplayer.ui.util.rememberTabletopHinge

internal val NowPlayingLandscapeContentVerticalPadding = 8.dp
internal val NowPlayingPortraitContentVerticalPadding = 12.dp
private val NowPlayingTabletopTopBarHeight = 56.dp
private val NowPlayingTabletopMinCoverHeight = 120.dp
private val NowPlayingTabletopMinControlsHeight = 200.dp
private val NowPlayingTabletopPaneSpacing = 24.dp
private val NowPlayingTabletopCoverPadding = 8.dp
private val NowPlayingTabletopSectionGap = 6.dp

/** 半折叠立在桌面时的上下分界, 以播放页内容区顶部为零点 */
internal data class NowPlayingTabletopFold(val upperHeight: Dp, val lowerTop: Dp) {
    /** 任意一半放不下对应内容时不拆分, 仍按整块屏幕排布 */
    fun splits(
        availableHeight: Dp,
        coverTop: Dp = NowPlayingTabletopTopBarHeight,
        controlsHeight: Dp = NowPlayingTabletopMinControlsHeight
    ): Boolean = upperHeight - coverTop >= NowPlayingTabletopMinCoverHeight &&
        availableHeight - lowerTop >= controlsHeight
}

internal fun Density.resolveNowPlayingTabletopFold(hinge: TabletopHinge, contentTopPx: Int): NowPlayingTabletopFold =
    NowPlayingTabletopFold(
        upperHeight = (hinge.topPx - contentTopPx).toDp(),
        lowerTop = (hinge.bottomPx - contentTopPx).toDp()
    )

/** 打开动画会逐帧移动播放页, 所以按安全区和固定内边距换算折痕, 不读取实时布局坐标 */
@Composable
internal fun rememberNowPlayingTabletopFold(contentVerticalPadding: Dp): NowPlayingTabletopFold? {
    val hinge = rememberTabletopHinge() ?: return null
    val density = LocalDensity.current
    val contentTopPx = WindowInsets.safeDrawing.getTop(density) +
        with(density) { contentVerticalPadding.roundToPx() }
    return density.resolveNowPlayingTabletopFold(hinge, contentTopPx)
}

/** 上半屏只放观看内容, 下半屏平放在桌面上, 集中放需要触摸的控件 */
@Composable
internal fun NowPlayingTabletopLayout(
    fold: NowPlayingTabletopFold,
    topBar: @Composable () -> Unit,
    cover: @Composable (Modifier) -> Unit,
    identity: @Composable () -> Unit,
    progress: @Composable () -> Unit,
    controls: @Composable () -> Unit,
    toolbar: @Composable () -> Unit,
    lyrics: (@Composable () -> Unit)?
) {
    Column(
        modifier = Modifier.fillMaxSize().testTag("nowPlayingTabletopLayout"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(fold.upperHeight).testTag("nowPlayingTabletopUpperHalf"),
            horizontalArrangement = Arrangement.spacedBy(NowPlayingTabletopPaneSpacing)
        ) {
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight().testTag("nowPlayingPlayerPane"),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                topBar()
                cover(Modifier.fillMaxWidth().weight(1f).padding(vertical = NowPlayingTabletopCoverPadding))
            }
            if (lyrics != null) {
                Box(Modifier.weight(1f).fillMaxHeight().testTag("nowPlayingLyricPane")) { lyrics() }
            }
        }
        Spacer(Modifier.height(fold.lowerTop - fold.upperHeight))
        val scroll = rememberScrollState()
        Column(
            modifier = Modifier.widthIn(max = NowPlayingTabletPortraitContentMaxWidth).fillMaxWidth().weight(1f)
                .testTag("nowPlayingTabletopLowerHalf")
                .verticalScroll(scroll, enabled = hasMeasuredPortraitOverflow(scroll.maxValue)),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(NowPlayingTabletopSectionGap, Alignment.CenterVertically)
        ) {
            identity()
            progress()
            controls()
            toolbar()
        }
    }
}
