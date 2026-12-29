package moe.ouom.neriplayer.ui.screen.nowplaying.vinyl

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackToolbarItem
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTrackIdentityLayout
import moe.ouom.neriplayer.ui.screen.nowplaying.rememberHasMeasuredPortraitOverflow
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingTabletImmersiveContentWidth
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingTrackIdentityPresentation

/** 唱片比正文窄一点，圆的东西顶满两边会显得挤 */
private const val DISC_WIDTH = 0.94f

/** 量行高用的，中日韩的字最高 */
private const val TALL_TEXT = "国Åg"

private val SmallestDisc = 132.dp
private val SmallestGap = 12.dp

/** 唱片和歌名靠在一起，算一整块 */
private val LargestTitleGap = 44.dp

/** 单位都是像素 */
internal data class VinylPagePlacement(val height: Int, val disc: Int, val discTop: Int, val blockTop: Int)

/**
 * 顶栏在最上面，唱片、歌名和按键是一块，整块放在剩下的地方偏上一点
 *
 * 放不下时先缩小唱片，再不行就让整页可以滚动
 */
internal fun placeVinylPage(viewport: Int, width: Int, topBar: Int, block: Int, sizes: VinylPageSizes): VinylPagePlacement {
    val height = maxOf(viewport, topBar + block + minOf(sizes.smallestDisc, width) + sizes.smallestGap * 2)
    val room = height - topBar - block
    val disc = minOf((width * DISC_WIDTH).toInt(), room - sizes.smallestGap * 2)
    val spare = room - disc
    val titleGap = (spare * 0.36f).toInt().coerceIn(sizes.smallestGap, maxOf(sizes.smallestGap, sizes.largestTitleGap))
    val above = ((spare - titleGap) * 0.5f).toInt()
    return VinylPagePlacement(height, disc, topBar + above, topBar + above + disc + titleGap)
}

internal class VinylPageSizes(val smallestDisc: Int, val smallestGap: Int, val largestTitleGap: Int)

/** 竖屏的一整页。平板上收在中间一栏，不让唱片和进度条铺满整个屏幕 */
@Composable
internal fun VinylPortraitPage(
    tablet: Boolean,
    modifier: Modifier,
    topBar: @Composable () -> Unit,
    disc: @Composable () -> Unit,
    block: @Composable ColumnScope.() -> Unit
) {
    if (!tablet) return VinylColumn(null, modifier.fillMaxSize(), topBar, disc, block)
    BoxWithConstraints(modifier.fillMaxSize()) {
        VinylColumn(resolveNowPlayingTabletImmersiveContentWidth(maxWidth, maxHeight), Modifier.fillMaxSize(), topBar, disc, block)
    }
}

/** 正文只占中间 [columnWidth] 宽，能滚动的地方却是整页。滚动区域会裁掉外面的东西，太窄了滑动的唱片就会被切掉 */
@Composable
private fun VinylColumn(
    columnWidth: Dp?,
    modifier: Modifier,
    topBar: @Composable () -> Unit,
    disc: @Composable () -> Unit,
    block: @Composable ColumnScope.() -> Unit
) {
    val scroll = rememberScrollState()
    Layout(
        contents = listOf(
            topBar, { Box(Modifier.testTag("nowPlayingVinylDisc")) { disc() } },
            { Column(Modifier.testTag("nowPlayingVinylControls"), horizontalAlignment = Alignment.CenterHorizontally, content = block) }
        ),
        modifier = modifier.testTag("nowPlayingVinylPage").verticalScroll(scroll, enabled = rememberHasMeasuredPortraitOverflow(scroll))
    ) { (bars, discs, blocks), constraints ->
        val page = constraints.maxWidth
        val width = columnWidth?.roundToPx()?.coerceAtMost(page) ?: page
        val loose = Constraints(maxWidth = width)
        val bar = bars.map { it.measure(loose) }
        val under = blocks.map { it.measure(loose) }
        val sizes = VinylPageSizes(SmallestDisc.roundToPx(), SmallestGap.roundToPx(), LargestTitleGap.roundToPx())
        val place = placeVinylPage(constraints.minHeight, width, bar.maxOf { it.height }, under.maxOf { it.height }, sizes)
        val record = discs.map { it.measure(Constraints.fixed(place.disc, place.disc)) }
        layout(page, place.height) {
            bar.forEach { it.placeRelative((page - width) / 2, 0) }
            record.forEach { it.placeRelative((page - it.width) / 2, place.discTop) }
            under.forEach { it.placeRelative((page - it.width) / 2, place.blockTop) }
        }
    }
}

/** 歌名和歌手在左，红心在右，两头都和进度条对齐。[iconInset] 是红心图标离按键边缘多远 */
@Composable
internal fun VinylTitleRow(
    layout: NowPlayingTrackIdentityLayout,
    iconInset: Dp,
    favorite: @Composable () -> Unit,
    identity: @Composable () -> Unit
) {
    Row(Modifier.fillMaxWidth().heightIn(min = tallTitleHeight(layout)), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).padding(end = 8.dp)) { identity() }
        Box(Modifier.offset(x = iconInset)) { favorite() }
    }
}

/** 中文、日文的一行比拉丁字母的高。一律按高的留，换歌时唱片和按键就不会跟着上下跳 */
@Composable
private fun tallTitleHeight(layout: NowPlayingTrackIdentityLayout): Dp {
    val text = resolveNowPlayingTrackIdentityPresentation(layout, MaterialTheme.typography)
    val measurer = rememberTextMeasurer(cacheSize = 2)
    val density = LocalDensity.current
    return remember(text.titleStyle, text.artistStyle, measurer, density) {
        val lines = listOf(text.titleStyle, text.artistStyle).map { measurer.measure(TALL_TEXT, it, maxLines = 1).size.height }
        with(density) { lines.sum().toDp() }
    }
}

/** 歌名下面的进度条和按键。红心和更多之外的按钮都在「更多」里 */
@Composable
internal fun VinylPageBlock(progress: @Composable () -> Unit, controls: @Composable () -> Unit) {
    Spacer(Modifier.height(14.dp))
    progress()
    Spacer(Modifier.height(10.dp))
    controls()
}

/** 「经典唱片」样式的红心在歌名旁边。手机横屏和半折时顶上是另外一组按钮，不归这里管 */
internal fun favoriteOnTopBar(vinyl: VinylPlayer?): Boolean = vinyl == null

/** 平板横屏也用同样的歌名行；手机横屏的红心已经和歌名在一行里了 */
internal fun vinylTitleInWideLayout(vinyl: VinylPlayer?, phoneLandscape: Boolean): Boolean = vinyl != null && !phoneLandscape

/** 矮一些的窗口里歌名用小一号的 */
internal fun vinylTitleLayout(compact: Boolean): NowPlayingTrackIdentityLayout =
    if (compact) NowPlayingTrackIdentityLayout.Compact else NowPlayingTrackIdentityLayout.LargeCover

/** 这一页上已经有的按钮，不用再列进「更多」 */
internal val VinylPageItems = listOf(PlaybackToolbarItem.QUEUE)

/** 左右各比原来的位置多占 [by]，不影响别处的排版 */
internal fun Modifier.outset(by: Dp): Modifier = layout { measurable, constraints ->
    val extra = by.roundToPx()
    val placeable = measurable.measure(constraints.offset(horizontal = extra * 2))
    layout((placeable.width - extra * 2).coerceAtLeast(0), placeable.height) { placeable.place(-extra, 0) }
}
