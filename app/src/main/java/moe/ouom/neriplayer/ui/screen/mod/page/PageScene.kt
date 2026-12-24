package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.mod.page.BarsBlock
import moe.ouom.neriplayer.mod.page.ChartBlock
import moe.ouom.neriplayer.mod.page.CoversBlock
import moe.ouom.neriplayer.mod.page.DividerBlock
import moe.ouom.neriplayer.mod.page.HeadingBlock
import moe.ouom.neriplayer.mod.page.InputBlock
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.ModBlock
import moe.ouom.neriplayer.mod.page.ModPageAction
import moe.ouom.neriplayer.mod.page.PageCoverShape
import moe.ouom.neriplayer.mod.page.PageInputKind
import moe.ouom.neriplayer.mod.page.ProgressBlock
import moe.ouom.neriplayer.mod.page.SelectBlock
import moe.ouom.neriplayer.mod.page.SliderBlock
import moe.ouom.neriplayer.mod.page.SpaceBlock
import moe.ouom.neriplayer.mod.page.SwitchBlock
import moe.ouom.neriplayer.ui.screen.mod.source.ModSongRows
import moe.ouom.neriplayer.ui.viewmodel.mod.ModPageViewModel

internal val PageInset = 16.dp
internal val PageMaxWidth = 840.dp

/** 画一页要用到的东西。[width] 是内容能用的宽度，[inset] 是两边留多宽，[songs] 只在有歌曲时才有，[list] 在不能滚动的地方为空 */
@Stable
internal class PageScene(
    val page: ModPageViewModel, val running: Set<Long>, val offlineMode: Boolean, val width: Dp, val songs: ModSongRows?,
    val turns: PageTurns, val list: LazyListState?, val inset: Dp
) {
    /** 去掉两边以后的宽度 */
    val inner: Dp get() = width - inset * 2

    fun isBusy(action: ModPageAction?): Boolean = action?.run?.let(running::contains) == true
}

/** 页面上的一块和它跟上下两块的关系。相邻的控件和列表连成一张卡片，之间没有空隙 */
@Immutable
internal data class PageSlot(val block: ModBlock, val gap: Dp, val joinsPrevious: Boolean, val joinsNext: Boolean)

internal fun pageSlots(blocks: List<ModBlock>): List<PageSlot> = blocks.mapIndexed { index, block ->
    val previous = blocks.getOrNull(index - 1)
    val joinsPrevious = isPanel(block) && previous != null && isPanel(previous)
    PageSlot(
        block, if (joinsPrevious) 0.dp else gapBetween(previous, block), joinsPrevious,
        joinsNext = isPanel(block) && blocks.getOrNull(index + 1)?.let(::isPanel) == true
    )
}

/** 放进卡片里的几种。空的列表不画卡片 */
private fun isPanel(block: ModBlock): Boolean = when (block) {
    is ListBlock -> block.items.isNotEmpty()
    is InputBlock -> block.kind != PageInputKind.Search
    is SwitchBlock, is SelectBlock, is SliderBlock, is ProgressBlock, is BarsBlock, is ChartBlock -> true
    else -> false
}

private fun gapBetween(previous: ModBlock?, block: ModBlock): Dp = when {
    previous == null -> 4.dp
    block is SpaceBlock || previous is SpaceBlock -> 0.dp
    block is HeadingBlock -> 24.dp
    previous is HeadingBlock -> 8.dp
    block is DividerBlock || previous is DividerBlock -> 16.dp
    else -> 12.dp
}

/** 一行放几个封面。手机竖屏上方的和宽的放两个，圆的放三个 */
internal fun coverColumns(inner: Dp, block: CoversBlock): Int {
    val smallest = when (block.shape) {
        PageCoverShape.Square -> 150.dp
        PageCoverShape.Round -> 104.dp
        PageCoverShape.Wide -> 170.dp
    }
    return ((inner + CoverGap) / (smallest + CoverGap)).toInt().coerceIn(2, 8)
}

internal val CoverGap = 14.dp

/** 很快就做完的动作不必闪一下转圈 */
@Composable
internal fun rememberSlow(busy: Boolean): Boolean {
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(busy) {
        if (busy) delay(SLOW_AFTER)
        slow = busy
    }
    return slow && busy
}

private val SLOW_AFTER = 300.milliseconds
