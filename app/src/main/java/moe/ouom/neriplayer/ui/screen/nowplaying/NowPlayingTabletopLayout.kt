package moe.ouom.neriplayer.ui.screen.nowplaying

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.NowPlayingParentSizedCover
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.util.TabletopHinge
import moe.ouom.neriplayer.ui.util.rememberTabletopHinge

private val NowPlayingTabletopMinStageHeight = 200.dp
private val NowPlayingTabletopMinConsoleHeight = 240.dp
private val NowPlayingTabletopSideBySideMinWidth = 560.dp
private val NowPlayingTabletopConsoleMaxWidth = 880.dp
private val NowPlayingTabletopPaneSpacing = 12.dp

// 封面和折痕之间的留白
private val NowPlayingTabletopHingeGap = 20.dp

private val NowPlayingTabletopTitleSpacing = 12.dp

// 歌词组件每行自带的左侧留白, 歌名缩进同样的距离才和歌词同一条左沿
private val NowPlayingTabletopLyricInset = 16.dp

// 顶栏图标自带点按留白, 内容缩进同样的距离后左右沿才对齐
internal val NowPlayingTabletopContentInset = 12.dp

/** 半折叠立在桌面时的上下分界, 以播放页内容区顶部为零点 */
@Immutable
internal data class NowPlayingTabletopFold(val upperHeight: Dp, val lowerTop: Dp)

/** 任意一半放不下对应内容时返回 null, 仍按整块屏幕排布 */
internal fun Density.resolveNowPlayingTabletopFold(
    hinge: TabletopHinge,
    contentTopPx: Int,
    contentBottomPx: Int
): NowPlayingTabletopFold? {
    val upperHeight = (hinge.topPx - contentTopPx).toDp()
    val lowerHeight = (contentBottomPx - hinge.bottomPx).toDp()
    if (upperHeight < NowPlayingTabletopMinStageHeight || lowerHeight < NowPlayingTabletopMinConsoleHeight) return null
    return NowPlayingTabletopFold(upperHeight, lowerTop = (hinge.bottomPx - contentTopPx).toDp())
}

/** 打开动画会逐帧移动播放页, 所以按窗口、安全区和固定内边距换算折痕, 不读取实时布局坐标 */
@Composable
internal fun rememberNowPlayingTabletopFold(contentVerticalPadding: Dp): NowPlayingTabletopFold? {
    val hinge = rememberTabletopHinge() ?: return null
    val density = LocalDensity.current
    val insets = WindowInsets.safeDrawing
    val paddingPx = with(density) { contentVerticalPadding.roundToPx() }
    return density.resolveNowPlayingTabletopFold(
        hinge = hinge,
        contentTopPx = insets.getTop(density) + paddingPx,
        contentBottomPx = LocalWindowInfo.current.containerSize.height - insets.getBottom(density) - paddingPx
    )
}

/** 横屏双栏始终有歌词栏, 竖屏跟随封面歌词开关; 沉浸模式只留封面和歌名 */
internal fun shouldShowNowPlayingTabletopLyrics(
    wideLandscape: Boolean,
    coverLyricsEnabled: Boolean,
    immersiveMode: Boolean,
    hasLyrics: Boolean
): Boolean = hasLyrics && !immersiveMode && (wideLandscape || coverLyricsEnabled)

/** 下半屏平放着按, 按键比手持时大一号; 窄屏按格宽收敛, 相邻按键之间始终留缝 */
internal fun resolveNowPlayingTabletopControlSizes(consoleWidth: Dp): NowPlayingControlBaseSizes {
    val slot = minOf(consoleWidth, NowPlayingTabletopConsoleMaxWidth) / PlaybackActionToolbarItemCount
    val secondary = minOf(slot * 0.76f, 64.dp)
    return NowPlayingControlBaseSizes(
        secondaryButtonSize = secondary,
        primaryButtonSize = minOf(slot, 92.dp),
        spacing = 0.dp,
        iconSize = secondary * 0.5f
    )
}

/** 半折叠时播放键横向撑满所在的格子, slot 为零时保持原来的正方形 */
internal fun Modifier.nowPlayingPlayKey(size: Dp, slot: Dp): Modifier =
    size(width = maxOf(size, minOf(slot * 0.95f, 152.dp)), height = size)

/** 上一首和下一首同样撑开并垫一层淡色底, 与播放键连成一组大按键; Clean 的按键没有底座 */
@Composable
internal fun Modifier.nowPlayingSkipKey(size: Dp, slot: Dp): Modifier {
    val key = size(width = maxOf(size, minOf(slot * 0.8f, 128.dp)), height = size)
    if (slot == 0.dp || NeriDesign.isClean) return key
    return key.clip(CircleShape).background(LocalContentColor.current.copy(alpha = 0.08f))
}

/**
 * 按键中心落在等宽格子的中心, 播放键一行和工具栏一行因此上下对齐;
 * 放大控件后格子放不下时退回等间距
 */
internal object NowPlayingTabletopGrid : Arrangement.Horizontal {
    override fun Density.arrange(
        totalSize: Int,
        sizes: IntArray,
        layoutDirection: LayoutDirection,
        outPositions: IntArray
    ) {
        val slot = totalSize.toFloat() / sizes.size
        val fits = sizes.asList().zipWithNext().all { (left, right) -> (left + right) / 2f <= slot }
        if (!fits) {
            with(Arrangement.SpaceBetween) { arrange(totalSize, sizes, layoutDirection, outPositions) }
            return
        }
        sizes.forEachIndexed { index, size ->
            val column = if (layoutDirection == LayoutDirection.Ltr) index else sizes.lastIndex - index
            outPositions[index] = (slot * (column + 0.5f) - size / 2f).roundToInt()
        }
    }
}

/** 上半屏立着当舞台, 只放观看内容; 下半屏平放在桌面上当控制台 */
@Composable
internal fun NowPlayingTabletopLayout(
    fold: NowPlayingTabletopFold,
    topBar: @Composable () -> Unit,
    cover: @Composable (Modifier, Dp) -> Unit,
    identity: @Composable (NowPlayingTrackIdentityLayout) -> Unit,
    progress: @Composable () -> Unit,
    controls: @Composable () -> Unit,
    toolbar: @Composable () -> Unit,
    lyricsVisible: Boolean,
    lyrics: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier.fillMaxSize().testTag("nowPlayingTabletopLayout")) {
        val sideBySide = maxWidth >= NowPlayingTabletopSideBySideMinWidth
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.fillMaxWidth().height(fold.upperHeight).testTag("nowPlayingTabletopStage")) {
                topBar()
                val content = Modifier.fillMaxWidth().weight(1f)
                    .padding(start = NowPlayingTabletopContentInset, top = 4.dp, end = NowPlayingTabletopContentInset)
                if (sideBySide) {
                    NowPlayingTabletopStageContent(cover, identity, lyrics.takeIf { lyricsVisible }, content)
                } else {
                    cover(content.padding(bottom = NowPlayingTabletopHingeGap), NowPlayingParentSizedCover)
                }
            }
            Spacer(Modifier.height(fold.lowerTop - fold.upperHeight))
            NowPlayingTabletopConsole(
                if (sideBySide) null else ({ identity(NowPlayingTrackIdentityLayout.Expanded) }),
                progress, controls, toolbar,
                Modifier.widthIn(max = NowPlayingTabletopConsoleMaxWidth).fillMaxWidth().weight(1f)
                    .padding(horizontal = NowPlayingTabletopContentInset)
            )
        }
    }
}

/** 歌名和歌词同在封面右侧; 歌词借封面下方的留白淡出到折痕, 矮窗口也能露出下一句; 没有歌词时歌名相对封面居中 */
@Composable
private fun NowPlayingTabletopStageContent(
    cover: @Composable (Modifier, Dp) -> Unit,
    identity: @Composable (NowPlayingTrackIdentityLayout) -> Unit,
    lyrics: (@Composable () -> Unit)?,
    modifier: Modifier
) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.CenterStart) {
        val coverSize = minOf(maxHeight - NowPlayingTabletopHingeGap, maxWidth * 0.48f)
        Row(
            modifier = Modifier.fillMaxWidth().height(coverSize + NowPlayingTabletopHingeGap),
            horizontalArrangement = Arrangement.spacedBy(NowPlayingTabletopPaneSpacing)
        ) {
            cover(Modifier.size(coverSize), coverSize)
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight()
                    .padding(bottom = if (lyrics == null) NowPlayingTabletopHingeGap else 0.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Box(Modifier.padding(start = NowPlayingTabletopLyricInset)) {
                    // 有歌词时歌词是主角, 歌名收小一号让位
                    identity(
                        if (lyrics != null) NowPlayingTrackIdentityLayout.Compact
                        else NowPlayingTrackIdentityLayout.LargeCover
                    )
                }
                if (lyrics != null) {
                    Spacer(Modifier.height(NowPlayingTabletopTitleSpacing))
                    Box(Modifier.fillMaxWidth().weight(1f).testTag("nowPlayingLyricPane")) { lyrics() }
                }
            }
        }
    }
}

@Composable
private fun NowPlayingTabletopConsole(
    identity: (@Composable () -> Unit)?,
    progress: @Composable () -> Unit,
    controls: @Composable () -> Unit,
    toolbar: @Composable () -> Unit,
    modifier: Modifier
) {
    val scroll = rememberScrollState()
    Column(
        modifier = modifier.testTag("nowPlayingTabletopConsole")
            .verticalScroll(scroll, enabled = hasMeasuredPortraitOverflow(scroll.maxValue)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceEvenly
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(NowPlayingTabletopTitleSpacing)
        ) {
            identity?.invoke()
            progress()
        }
        controls()
        // 次要操作降一级颜色, 让视线先落在播放键上
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) { toolbar() }
    }
}
