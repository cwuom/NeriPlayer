package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.mod.page.CoversBlock
import moe.ouom.neriplayer.mod.page.GridBlock
import moe.ouom.neriplayer.mod.page.IconBlock
import moe.ouom.neriplayer.mod.page.ImageBlock
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.ModBlock
import moe.ouom.neriplayer.mod.page.PageEdges
import moe.ouom.neriplayer.mod.page.PagerBlock
import moe.ouom.neriplayer.mod.page.SongsBlock
import moe.ouom.neriplayer.mod.page.TextBlock
import moe.ouom.neriplayer.mod.page.ViewAlign
import moe.ouom.neriplayer.mod.page.ViewBlock
import moe.ouom.neriplayer.mod.page.ViewJustify
import moe.ouom.neriplayer.mod.page.ViewLayout
import moe.ouom.neriplayer.mod.page.ViewSize
import moe.ouom.neriplayer.mod.page.ViewStyle
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.mod.rememberModIcon

/** 自由排版的一块 */
@Composable
internal fun PageView(block: ViewBlock, scene: PageScene, modifier: Modifier = Modifier) {
    val style = block.style
    // 能滑的一排把内边距留在里面，滑动时内容可以一直到边上
    val box = modifier.pageBox(if (block.slides) style.copy(padding = PageEdges.Zero) else style, block.animate, clicks(block, scene))
    OnPageFill(style) {
        CompositionLocalProvider(LocalPageInset provides 0.dp) {
            when (block.layout) {
                ViewLayout.Column -> ColumnView(block, scene, box)
                ViewLayout.Row -> if (block.slides) SlidingRow(block, scene, box) else RowView(block, scene, box)
                ViewLayout.Stack -> Box(box, style.align.corner(style.justify)) {
                    block.inside.forEach { child -> key(child.key) { PageChild(child, scene) } }
                }
                ViewLayout.Flow -> FlowRow(box, across(style), Arrangement.spacedBy(style.gap.dp)) {
                    block.inside.forEach { child -> key(child.key) { PageChild(child, scene) } }
                }
            }
        }
    }
}

@Composable
private fun RowView(block: ViewBlock, scene: PageScene, modifier: Modifier) {
    val style = block.style
    Row(modifier, across(style), style.align.vertical) {
        block.inside.forEach { child ->
            key(child.key) { PageChild(child, scene, weighted(child) { Modifier.weight(it) }.then(stretched(style.align) { Modifier.fillMaxHeight() })) }
        }
    }
}

/**
 * 左右能滑的一排，只画看得见的。里面写的百分比按看得见的宽度算，`weight` 没有意义
 *
 * 滑动方向上没有边界，所以每一块最宽和页面一样宽，里面再放一排能滑的也量得出大小
 */
@Composable
private fun SlidingRow(block: ViewBlock, scene: PageScene, modifier: Modifier) {
    val style = block.style
    val edges = style.padding
    LazyRow(
        modifier, contentPadding = PaddingValues(edges.left.dp, edges.top.dp, edges.right.dp, edges.bottom.dp),
        horizontalArrangement = across(style), verticalAlignment = style.align.vertical
    ) {
        items(block.inside, key = ModBlock::key, contentType = ModBlock::type) { child ->
            val part = boxOf(child)?.width?.part
            if (part == null) PageChild(child, scene, Modifier.widthIn(max = scene.width))
            else PageChild(filling(child), scene, Modifier.fillParentMaxWidth(part))
        }
    }
}

/** 连在一起的控件和列表还是拼成一张卡片，和写在页面上一样 */
@Composable
private fun ColumnView(block: ViewBlock, scene: PageScene, modifier: Modifier) {
    val style = block.style
    val groups = remember(block.inside) { joinedSlots(block.inside) }
    // 高度由内容决定时没有“剩下的”可分，比例写了也不算
    val bounded = style.height != null || style.ratio != null
    Column(modifier, down(style), style.align.horizontal) {
        groups.forEach { group ->
            val lead = group.first().block
            key(lead.key) {
                val own = if (bounded) weighted(lead) { Modifier.weight(it) } else Modifier
                val wide = stretched(style.align) { Modifier.fillMaxWidth() }
                if (group.size == 1) PageChild(lead, scene, own.then(wide)) else Column(wide) { group.forEach { PageChild(it.block, scene, slot = it) } }
            }
        }
    }
}

/** 相连的几块归成一组，组和组之间才留空 */
internal fun joinedSlots(blocks: List<ModBlock>): List<List<PageSlot>> {
    val groups = ArrayList<ArrayList<PageSlot>>()
    for (slot in pageSlots(blocks)) if (slot.joinsPrevious) groups.last() += slot else groups += arrayListOf(slot)
    return groups
}

internal fun boxOf(block: ModBlock): ViewStyle? = when (block) {
    is ViewBlock -> block.style
    is TextBlock -> block.box
    is ImageBlock -> block.box
    is IconBlock -> block.box
    else -> null
}

/** 百分比已经由外面算好了，图在里面占满就行，不能再乘一遍 */
private fun filling(block: ModBlock): ModBlock =
    if (block is ImageBlock) block.copy(box = block.box.copy(width = ViewSize(part = 1f))) else block

private inline fun weighted(block: ModBlock, weight: (Float) -> Modifier): Modifier = boxOf(block)?.weight?.let(weight) ?: Modifier

private inline fun stretched(align: ViewAlign, fill: () -> Modifier): Modifier = if (align == ViewAlign.Stretch) fill() else Modifier

/** 装在别的内容块里面的一块。长列表在这里不能边滚边画，所以只画前面的 */
@Composable
internal fun PageChild(
    block: ModBlock, scene: PageScene, modifier: Modifier = Modifier, slot: PageSlot = PageSlot(block, 0.dp, joinsPrevious = false, joinsNext = false)
): Unit = when (block) {
    is ViewBlock -> PageView(block, scene, modifier)
    is TextBlock -> PageText(block, scene, modifier)
    is ImageBlock -> PageImage(block, scene, modifier)
    is IconBlock -> PageIcon(block, scene, modifier)
    is ListBlock -> Column(modifier) { ShortRows(slot, block, scene) }
    is SongsBlock -> Column(modifier) { ShortSongs(block, scene) }
    is CoversBlock -> Column(modifier) { ShortCovers(block, scene) }
    is GridBlock -> Column(modifier) { ShortGrid(block, scene) }
    is PagerBlock -> Column(modifier) { ShortPager(block, scene) }
    else -> Box(modifier) { PageBlock(slot, scene) }
}

@Composable
private fun clicks(block: ViewBlock, scene: PageScene): Modifier {
    val named = if (block.title.isEmpty()) Modifier else Modifier.semantics(mergeDescendants = true) { contentDescription = block.title }
    val tap = block.action
    val hold = block.longAction
    if (tap == null && hold == null) return named
    val context = LocalContext.current
    return named.combinedClickable(
        role = Role.Button,
        onLongClick = hold?.let {
            {
                context.performHapticFeedback()
                scene.page.act(it)
            }
        }
    ) { tap?.let(scene.page::act) }
}

@Composable
internal fun PageIcon(block: IconBlock, scene: PageScene, modifier: Modifier = Modifier) {
    val icon = rememberModIcon(block.icon) ?: return
    val tap = block.action?.let { action -> Modifier.clickable(role = Role.Button) { scene.page.act(action) } } ?: Modifier
    val scheme = MaterialTheme.colorScheme
    Box(modifier.pageBox(block.box, inner = tap)) {
        Icon(icon, block.title.ifEmpty { null }, Modifier.size(block.size.dp), block.color?.let(scheme::inkOf) ?: LocalContentColor.current)
    }
}

private val ViewAlign.horizontal: Alignment.Horizontal
    get() = when (this) {
        ViewAlign.Center -> Alignment.CenterHorizontally
        ViewAlign.End -> Alignment.End
        else -> Alignment.Start
    }

private val ViewAlign.vertical: Alignment.Vertical
    get() = when (this) {
        ViewAlign.Center -> Alignment.CenterVertically
        ViewAlign.End -> Alignment.Bottom
        else -> Alignment.Top
    }

/** 叠在一起时 `align` 管左右，`justify` 管上下 */
private fun ViewAlign.corner(justify: ViewJustify): Alignment = BiasAlignment(
    when (this) {
        ViewAlign.Center -> 0f
        ViewAlign.End -> 1f
        else -> -1f
    },
    when (justify) {
        ViewJustify.Start -> -1f
        ViewJustify.End -> 1f
        else -> 0f
    }
)

/** 把多出来的地方分到中间的三种，`gap` 就不算了 */
private fun spread(justify: ViewJustify): Arrangement.HorizontalOrVertical? = when (justify) {
    ViewJustify.Between -> Arrangement.SpaceBetween
    ViewJustify.Around -> Arrangement.SpaceAround
    ViewJustify.Evenly -> Arrangement.SpaceEvenly
    else -> null
}

internal fun across(style: ViewStyle): Arrangement.Horizontal = spread(style.justify) ?: Arrangement.spacedBy(
    style.gap.dp,
    when (style.justify) {
        ViewJustify.Center -> Alignment.CenterHorizontally
        ViewJustify.End -> Alignment.End
        else -> Alignment.Start
    }
)

internal fun down(style: ViewStyle): Arrangement.Vertical = spread(style.justify) ?: Arrangement.spacedBy(
    style.gap.dp,
    when (style.justify) {
        ViewJustify.Center -> Alignment.CenterVertically
        ViewJustify.End -> Alignment.Bottom
        else -> Alignment.Top
    }
)
