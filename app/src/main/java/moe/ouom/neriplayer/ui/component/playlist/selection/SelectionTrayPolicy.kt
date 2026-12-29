package moe.ouom.neriplayer.ui.component.playlist.selection

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.coerceAtLeast
import moe.ouom.neriplayer.ui.component.common.MIN_LABEL_SCALE
import moe.ouom.neriplayer.ui.component.common.segmentedLabelScale

internal const val SELECTION_TRAY_COVERS = 3

/** 按钮分成两排时托盘最宽到这里 */
internal val SelectionTrayMaxWidth = 440.dp
internal val SelectionTrayEdge = 8.dp
internal val SelectionTrayButtonGap = 8.dp
internal val SelectionTrayButtonPadding = 16.dp
internal val SelectionTrayIconSize = 20.dp
internal val SelectionTrayIconGap = 6.dp
internal val SelectionToolSize = 44.dp
internal val SelectionCoverSize = 40.dp
internal val SelectionCoverStep = 14.dp
internal val SelectionCoverStart = 6.dp
private val CoverStackWidth = SelectionCoverSize + SelectionCoverStep * (SELECTION_TRAY_COVERS - 1)
private val CoverStackGap = 12.dp

/** 排成一排时封面和图标之间多留一点空隙，再宽的屏幕上托盘也只有这么宽 */
private val TraySlack = 16.dp

/** 托盘怎么排。[stacked] 时封面和图标在上面一排，两个按钮在下面一排 */
internal data class SelectionTrayPlan(
    val stacked: Boolean,
    val showCovers: Boolean,
    val showIcons: Boolean,
    val labelScale: Float,
    val width: Dp
) {
    val height: Dp get() = if (stacked) SelectionTrayTallHeight else SelectionTrayHeight

    /** 文字画出来宽 [label] 的按钮至少要多宽 */
    fun buttonWidth(label: Dp): Dp =
        SelectionTrayButtonPadding * 2 + label + if (showIcons) SelectionTrayIconSize + SelectionTrayIconGap else 0.dp
}

/**
 * 宽屏上全部排成一排，放不下就分成两排。两排还放不下时，先去掉按钮上的图标，再缩小按钮的字，文字不截断
 *
 * [labels] 是两个按钮的文字一共多宽，[tools] 是图标按钮的个数。[short] 是横放的手机，托盘高了列表就没地方，宁可不要封面也只排一排。
 * [fontScale] 是系统的字号，调大了的字可以多缩一些，缩完仍不比默认字号缩到底的小
 */
internal fun planSelectionTray(available: Dp, labels: Dp, tools: Int, short: Boolean = false, fontScale: Float = 1f): SelectionTrayPlan {
    val covers = SelectionCoverStart + CoverStackWidth + CoverStackGap
    val icons = (SelectionTrayIconSize + SelectionTrayIconGap) * 2
    val toolRow = SelectionTrayEdge * 2 + SelectionToolSize * tools
    val buttonRow = SelectionTrayEdge * 2 + SelectionTrayButtonPadding * 4 + SelectionTrayButtonGap
    val oneRow = toolRow + SelectionTrayButtonPadding * 4 + SelectionTrayButtonGap * 2 + labels
    return when {
        available >= oneRow + covers + icons ->
            SelectionTrayPlan(false, showCovers = true, showIcons = true, 1f, minOf(available, oneRow + covers + icons + TraySlack))
        short && available >= oneRow + covers -> SelectionTrayPlan(false, showCovers = true, showIcons = false, 1f, available)
        short && available >= oneRow -> SelectionTrayPlan(false, showCovers = false, showIcons = false, 1f, oneRow)
        else -> {
            val width = minOf(available, SelectionTrayMaxWidth)
            SelectionTrayPlan(
                stacked = true,
                showCovers = width >= toolRow + covers,
                showIcons = width >= buttonRow + labels + icons,
                labelScale = segmentedLabelScale(labels, (width - buttonRow).coerceAtLeast(1.dp), MIN_LABEL_SCALE / fontScale.coerceAtLeast(1f)),
                width = width
            )
        }
    }
}

/** 记住歌是按什么先后选中的，托盘上的封面后选的在前 */
internal class SelectionTickOrder<T> {
    private class Tick<T>(var item: T, var round: Int)

    /** 按选中的先后排着，再放一次已有的键不会改变它的位置 */
    private val ticks = LinkedHashMap<String, Tick<T>>()
    private var round = 0

    /**
     * 返回最后选中的几首，越靠后越新。一次选中很多首时按它们在 [selected] 里的先后
     *
     * 每勾一首都会调用，全选以后有几千首，所以一直用同一张表，只为新选中的歌分配对象
     */
    fun latest(selected: List<T>, count: Int = SELECTION_TRAY_COVERS, keyOf: (T) -> String): List<T> {
        round++
        for (item in selected) {
            val tick = ticks.getOrPut(keyOf(item)) { Tick(item, round) }
            tick.item = item
            tick.round = round
        }
        ticks.values.removeAll { it.round != round }
        return newest(count)
    }

    /** 标准库的 drop 数到第几首时会给每一首都造一个数字对象，这里自己数 */
    private fun newest(count: Int): List<T> {
        val newest = ArrayList<T>(count)
        var before = ticks.size - count
        for (tick in ticks.values) {
            if (before-- <= 0) newest += tick.item
        }
        return newest
    }
}
