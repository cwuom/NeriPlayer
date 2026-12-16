package moe.ouom.neriplayer.ui.screen.nowplaying

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import moe.ouom.neriplayer.ui.util.TabletopHinge
import moe.ouom.neriplayer.ui.util.rememberTabletopHinge

private val NowPlayingTabletopMinStageHeight = 200.dp
private val NowPlayingTabletopMinConsoleHeight = 240.dp

// 低于这个宽度时歌词接在歌名下面, 不再单独一栏
private val NowPlayingTabletopSideLyricsMinWidth = 590.dp
private val NowPlayingTabletopBodyMaxWidth = 960.dp

// 宽屏上封面到工具栏这一栏的宽度: 最多占版心的 45%, 其余给歌词; 最窄也要排得下五个按键
private const val NowPlayingTabletopMainColumnFraction = 0.45f
private val NowPlayingTabletopMainColumnMinWidth = 272.dp
private val NowPlayingTabletopMainColumnMaxWidth = 400.dp

// 沉浸模式下封面这一栏放宽, 歌词仍有近一半
private const val NowPlayingTabletopImmersiveColumnFraction = 0.52f
private val NowPlayingTabletopImmersiveColumnMaxWidth = 480.dp
private val NowPlayingTabletopImmersivePaneSpacing = 20.dp

// 封面越过折痕时, 给歌名和它上下的留白预留的高度
private val NowPlayingTabletopTitleReserve = 96.dp
private val NowPlayingTabletopPaneSpacing = 40.dp

// 进度, 按键和工具栏合起来最多占页面的三成
internal const val NowPlayingTabletopConsoleMaxFraction = 0.3f

// 歌词夹在中间时控制区收紧, 把高度让给歌词
private val NowPlayingTabletopTightConsoleHeight = 232.dp

// 上半屏矮于这个高度时不再单独留一行顶栏, 返回键退到侧边, 高度全部留给封面和歌词
private val NowPlayingTabletopShortStageHeight = 340.dp
private val NowPlayingTabletopTopGap = 4.dp
private val NowPlayingTabletopShortStageTopGap = 12.dp

// 封面和歌名离折痕的留白, 两段加起来就是封面到歌名的距离
private val NowPlayingTabletopHingeGap = 12.dp
private val NowPlayingTabletopTitleSpacing = 20.dp

// 歌词每行自带的左侧留白, 窄屏往左收回来才和歌名同一条左沿
private val NowPlayingTabletopLyricInset = 16.dp

// 有评论键时三个按键一起收窄, 给歌名让位
private val NowPlayingTabletopTitleActionsMaxWidth = 240.dp

// 顶栏图标自带点按留白, 内容缩进同样的距离后左右沿才对齐
private val NowPlayingTabletopContentInset = 12.dp

// 更多键的三个点画在按键正中, 往外让出这一截才贴着封面右沿
private val NowPlayingTabletopTitleActionsOutset = 20.dp

// 返回键占一列, 另一侧留出同样的宽度, 版心保持居中
private val NowPlayingTabletopGutter = 56.dp

/** 只比平板版式大一档, 版面留给封面和歌词 */
internal val NowPlayingTabletopControlSizes = NowPlayingControlBaseSizes(
    secondaryButtonSize = 48.dp,
    primaryButtonSize = 60.dp,
    spacing = 0.dp,
    iconSize = 24.dp
)

/** 半折叠立在桌面时的上下分界, 以播放页内容区顶部为零点 */
@Immutable
internal data class NowPlayingTabletopFold(val upperHeight: Dp, val lowerTop: Dp) {
    /** 整块柔性屏的折痕没有宽度, 画面可以连续穿过 */
    val isSeamless: Boolean get() = lowerTop <= upperHeight
}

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

/** 横屏双栏始终有歌词栏, 竖屏跟随封面歌词开关; 沉浸模式不影响歌词 */
internal fun shouldShowNowPlayingTabletopLyrics(
    wideLandscape: Boolean,
    coverLyricsEnabled: Boolean,
    hasLyrics: Boolean
): Boolean = hasLyrics && (wideLandscape || coverLyricsEnabled)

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

/** 折痕以下的各段内容, 从上到下排列 */
@Immutable
internal class NowPlayingTabletopPlayer(
    val identity: @Composable () -> Unit,
    val actions: @Composable () -> Unit,
    val progress: @Composable () -> Unit,
    val controls: @Composable () -> Unit,
    val toolbar: @Composable () -> Unit
)

@Immutable
internal data class NowPlayingTabletopMetrics(
    val wide: Boolean,
    val horizontalInset: Dp,
    val contentTop: Dp,
    val coverSize: Dp,
    val coverAreaHeight: Dp,
    val columnWidth: Dp
)

/** 有没有歌词都用同一套尺寸; [immersive] 只放大封面这一栏, 歌词照常显示 */
internal fun resolveNowPlayingTabletopMetrics(
    pageSize: DpSize,
    fold: NowPlayingTabletopFold,
    backBarHeight: Dp,
    immersive: Boolean
): NowPlayingTabletopMetrics {
    val wide = pageSize.width >= NowPlayingTabletopSideLyricsMinWidth
    val shortStage = wide && fold.upperHeight < NowPlayingTabletopShortStageHeight
    val contentTop = if (shortStage) NowPlayingTabletopShortStageTopGap else backBarHeight + NowPlayingTabletopTopGap
    val inset = if (shortStage) NowPlayingTabletopGutter else resolveNowPlayingTabletopInset(wide, immersive)
    val contentWidth = minOf(pageSize.width, NowPlayingTabletopBodyMaxWidth) - inset * 2
    val columnMaxWidth = resolveNowPlayingTabletopColumnWidth(contentWidth, wide, immersive)
    val stageHeight = fold.upperHeight - contentTop - NowPlayingTabletopHingeGap
    val belowHinge = resolveNowPlayingTabletopCoverOverhang(pageSize.height, fold, immersive && wide)
    val coverSize = minOf(stageHeight + belowHinge, columnMaxWidth)
    return NowPlayingTabletopMetrics(
        wide = wide,
        horizontalInset = inset,
        contentTop = contentTop,
        coverSize = coverSize,
        coverAreaHeight = maxOf(stageHeight, coverSize),
        columnWidth = if (wide) maxOf(coverSize, NowPlayingTabletopMainColumnMinWidth) else columnMaxWidth
    )
}

private fun resolveNowPlayingTabletopInset(wide: Boolean, immersive: Boolean): Dp =
    if (immersive && !wide) 0.dp else NowPlayingTabletopContentInset

private fun resolveNowPlayingTabletopColumnWidth(contentWidth: Dp, wide: Boolean, immersive: Boolean): Dp = when {
    !wide -> minOf(contentWidth, NowPlayingTabletopMainColumnMaxWidth)
    immersive ->
        minOf(contentWidth * NowPlayingTabletopImmersiveColumnFraction, NowPlayingTabletopImmersiveColumnMaxWidth)
    else -> minOf(contentWidth * NowPlayingTabletopMainColumnFraction, NowPlayingTabletopMainColumnMaxWidth)
}

/** 上半屏的高度已经用满, 沉浸模式想再大只能往折痕下面长; 有实体铰链遮挡时不越过 */
private fun resolveNowPlayingTabletopCoverOverhang(
    pageHeight: Dp,
    fold: NowPlayingTabletopFold,
    immersive: Boolean
): Dp {
    if (!immersive || !fold.isSeamless) return 0.dp
    val coverBottom = pageHeight * (1f - NowPlayingTabletopConsoleMaxFraction) - NowPlayingTabletopTitleReserve
    return maxOf(coverBottom - fold.upperHeight + NowPlayingTabletopHingeGap, 0.dp)
}

/**
 * 封面停在折痕以上, 歌名和控制区从折痕以下紧接着排, 同宽同边, 看上去是一整组;
 * 歌词在右侧从顶通到底, 窄屏则夹在歌名和控制区之间, 没有歌词时这一组居中;
 * 沉浸模式放大封面, 宽屏上封面可以越过折痕, 歌名和控制区跟着下移
 */
@Composable
internal fun NowPlayingTabletopLayout(
    fold: NowPlayingTabletopFold,
    immersive: Boolean,
    backBarHeight: Dp,
    backBar: @Composable () -> Unit,
    cover: @Composable (Modifier, Dp) -> Unit,
    lyrics: (@Composable () -> Unit)?,
    player: NowPlayingTabletopPlayer,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(
        modifier = modifier.fillMaxSize().testTag("nowPlayingTabletopLayout"),
        contentAlignment = Alignment.TopCenter
    ) {
        val metrics = resolveNowPlayingTabletopMetrics(DpSize(maxWidth, maxHeight), fold, backBarHeight, immersive)
        val consoleMaxHeight = maxHeight * NowPlayingTabletopConsoleMaxFraction
        val paneSpacing = if (immersive) NowPlayingTabletopImmersivePaneSpacing else NowPlayingTabletopPaneSpacing
        Row(
            modifier = Modifier.widthIn(max = NowPlayingTabletopBodyMaxWidth).fillMaxSize()
                .padding(start = metrics.horizontalInset, top = metrics.contentTop, end = metrics.horizontalInset),
            horizontalArrangement = Arrangement.spacedBy(paneSpacing, Alignment.CenterHorizontally)
        ) {
            Column(Modifier.width(metrics.columnWidth).fillMaxHeight()) {
                NowPlayingTabletopCover(fold, metrics, cover)
                NowPlayingTabletopLowerColumn(player, lyrics.takeIf { !metrics.wide }, consoleMaxHeight)
            }
            lyrics.takeIf { metrics.wide }?.let { pane ->
                Box(Modifier.weight(1f).fillMaxHeight().testTag("nowPlayingLyricPane")) { pane() }
            }
        }
        Box(Modifier.fillMaxWidth()) { backBar() }
    }
}

/** 封面平时贴着折痕上沿, 并把折痕和两侧留白一起让出来 */
@Composable
private fun NowPlayingTabletopCover(
    fold: NowPlayingTabletopFold,
    metrics: NowPlayingTabletopMetrics,
    cover: @Composable (Modifier, Dp) -> Unit
) {
    Box(
        modifier = Modifier.fillMaxWidth().height(metrics.coverAreaHeight),
        contentAlignment = Alignment.BottomCenter
    ) {
        cover(Modifier.size(metrics.coverSize), metrics.coverSize)
    }
    Spacer(Modifier.height(fold.lowerTop - fold.upperHeight + NowPlayingTabletopHingeGap * 2))
}

@Composable
private fun ColumnScope.NowPlayingTabletopLowerColumn(
    player: NowPlayingTabletopPlayer,
    lyrics: (@Composable () -> Unit)?,
    consoleMaxHeight: Dp
) {
    NowPlayingTabletopTitleRow(player)
    if (lyrics == null) {
        Spacer(Modifier.height(NowPlayingTabletopTitleSpacing))
        NowPlayingTabletopConsole(player, Modifier.fillMaxWidth().height(consoleMaxHeight))
        return
    }
    Box(
        Modifier.weight(1f).fillMaxWidth().offset(x = -NowPlayingTabletopLyricInset).testTag("nowPlayingLyricPane")
    ) { lyrics() }
    NowPlayingTabletopConsole(
        player = player,
        modifier = Modifier.fillMaxWidth().height(minOf(consoleMaxHeight, NowPlayingTabletopTightConsoleHeight))
    )
}

@Composable
private fun NowPlayingTabletopTitleRow(player: NowPlayingTabletopPlayer) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { player.identity() }
        Box(
            Modifier.widthIn(max = NowPlayingTabletopTitleActionsMaxWidth).offset(x = NowPlayingTabletopTitleActionsOutset)
        ) { player.actions() }
    }
}

@Composable
private fun NowPlayingTabletopConsole(player: NowPlayingTabletopPlayer, modifier: Modifier) {
    val scroll = rememberScrollState()
    Column(
        modifier = modifier.testTag("nowPlayingTabletopConsole")
            .verticalScroll(scroll, enabled = hasMeasuredPortraitOverflow(scroll.maxValue)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        player.progress()
        player.controls()
        // 次要操作降一级颜色, 让视线先落在播放键上
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
            player.toolbar()
        }
    }
}
