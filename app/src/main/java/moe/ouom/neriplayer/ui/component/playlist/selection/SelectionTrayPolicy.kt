package moe.ouom.neriplayer.ui.component.playlist.selection

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.component.common.MIN_LABEL_SCALE

internal const val SELECTION_TRAY_COVERS = 3

/** 按钮分成两排时托盘最宽到这里 */
internal val SelectionTrayMaxWidth = 440.dp
internal val SelectionTrayEdge = 8.dp
internal val SelectionTrayButtonGap = 8.dp
internal val SelectionTrayButtonPadding = 16.dp
internal val SelectionTrayIconSize = 20.dp
internal val SelectionTrayIconGap = 6.dp
internal val SelectionToolSize = 44.dp

/** 横放的手机上一排放不下时，图标和按钮都收紧一些，不分成两排。图标先收到前一种，还放不下再收到后一种 */
private val TightToolSizes = listOf(40.dp, 36.dp)
private val TightButtonPadding = 10.dp

/** 分成两排、字也缩到底以后，按钮两边至少留这么多 */
private val SmallestButtonPadding = 4.dp
internal val SelectionCoverSize = 40.dp
internal val SelectionCoverStep = 14.dp
internal val SelectionCoverStart = 6.dp
private val CoverStackGap = 12.dp
private const val LABEL_SCALE_STEP = 0.05f

/** 每一项的宽度各自取整到像素，加起来会比算出来的多几个像素 */
private val PixelSlack = 4.dp

/** 排成一排时封面和图标之间多留一点空隙，再宽的屏幕上托盘也只有这么宽 */
private val TraySlack = 16.dp

/** 托盘怎么排。[stacked] 时封面和图标在上面一排，两个按钮在下面一排 */
internal data class SelectionTrayPlan(
    val stacked: Boolean,
    /** 放得下几张封面 */
    val covers: Int,
    val showIcons: Boolean,
    val labelScale: Float,
    val width: Dp,
    val toolSize: Dp = SelectionToolSize,
    val buttonPadding: Dp = SelectionTrayButtonPadding
) {
    val showCovers: Boolean get() = covers > 0
    val height: Dp get() = if (stacked) SelectionTrayTallHeight else SelectionTrayHeight

    /** 文字画出来宽 [label] 的按钮至少要多宽 */
    fun buttonWidth(label: Dp): Dp =
        buttonPadding * 2 + label + if (showIcons) SelectionTrayIconSize + SelectionTrayIconGap else 0.dp
}

/** 叠放着的 [covers] 张封面连同两边的空隙一共多宽 */
private fun coverStackWidth(covers: Int): Dp =
    if (covers == 0) 0.dp else SelectionCoverStart + SelectionCoverSize + SelectionCoverStep * (covers - 1) + CoverStackGap

/** 图标和两个按钮排成一排时，除了按钮的文字还要多宽 */
private fun rowWidth(tools: Int, toolSize: Dp, buttonPadding: Dp): Dp =
    SelectionTrayEdge * 2 + toolSize * tools + buttonPadding * 4 + SelectionTrayButtonGap * 2 + PixelSlack

/**
 * 宽屏上全部排成一排，放不下就分成两排。两排还放不下时，上面一排少放几张封面，下面一排先去掉按钮上的图标，再缩小按钮的字，文字不截断
 *
 * [tools] 是图标按钮的个数，[labels] 返回字号缩放以后两个按钮的文字一共多宽。[short] 是横放的手机，托盘高了列表就没地方，宁可不要封面也只排一排。
 * [fontScale] 是系统的字号，调大了的字可以多缩一些，缩完仍不比默认字号缩到底的小
 */
internal fun planSelectionTray(
    available: Dp,
    tools: Int,
    short: Boolean = false,
    fontScale: Float = 1f,
    labels: (scale: Float) -> Dp
): SelectionTrayPlan {
    val covers = coverStackWidth(SELECTION_TRAY_COVERS)
    val icons = (SelectionTrayIconSize + SelectionTrayIconGap) * 2
    val oneRow = rowWidth(tools, SelectionToolSize, SelectionTrayButtonPadding) + labels(1f)
    val smallest = MIN_LABEL_SCALE / fontScale.coerceAtLeast(1f)
    return when {
        available >= oneRow + covers + icons ->
            SelectionTrayPlan(false, SELECTION_TRAY_COVERS, showIcons = true, 1f, minOf(available, oneRow + covers + icons + TraySlack))
        short && available >= oneRow + covers -> SelectionTrayPlan(false, SELECTION_TRAY_COVERS, showIcons = false, 1f, available)
        short && available >= oneRow -> SelectionTrayPlan(false, covers = 0, showIcons = false, 1f, oneRow)
        else -> TightToolSizes.takeIf { short }?.firstNotNullOfOrNull { planTightTray(available, tools, it, smallest, labels) }
            ?: planTallTray(available, tools, smallest, labels)
    }
}

/** 收紧以后仍排成一排，连字缩到底也放不下时返回 null */
private fun planTightTray(available: Dp, tools: Int, toolSize: Dp, smallest: Float, labels: (Float) -> Dp): SelectionTrayPlan? {
    val row = rowWidth(tools, toolSize, TightButtonPadding)
    val scale = largestLabelScale(available - row, smallest, labels)
    val width = row + labels(scale)
    if (width > available) return null
    return SelectionTrayPlan(false, covers = 0, showIcons = false, scale, width, toolSize, TightButtonPadding)
}

private fun planTallTray(available: Dp, tools: Int, smallest: Float, labels: (Float) -> Dp): SelectionTrayPlan {
    val width = minOf(available, SelectionTrayMaxWidth)
    val inside = width - SelectionTrayEdge * 2
    // 小窗、分屏和放大了的界面里，图标加起来可能比托盘还宽
    val toolSize = minOf(SelectionToolSize, inside / tools.coerceAtLeast(1))
    val textRoom = inside - SelectionTrayButtonPadding * 4 - SelectionTrayButtonGap - PixelSlack
    val scale = largestLabelScale(textRoom, smallest, labels)
    return SelectionTrayPlan(
        stacked = true,
        covers = (SELECTION_TRAY_COVERS downTo 1).firstOrNull { inside >= toolSize * tools + coverStackWidth(it) } ?: 0,
        showIcons = textRoom >= labels(1f) + (SelectionTrayIconSize + SelectionTrayIconGap) * 2,
        labelScale = scale,
        width = width,
        toolSize = toolSize,
        // 字缩到底还放不下时，按钮两边的空隙也让出来
        buttonPadding = (SelectionTrayButtonPadding + (textRoom - labels(scale)) / 4).coerceIn(SmallestButtonPadding, SelectionTrayButtonPadding)
    )
}

/** 能放进 [room] 的最大一档字号，都放不下时是 [smallest]。系统放大字号以后字宽不随字号等比变化，每一档都要看真实的宽度 */
private fun largestLabelScale(room: Dp, smallest: Float, labels: (Float) -> Dp): Float {
    var scale = 1f
    while (scale > smallest && labels(scale) > room) scale = (scale - LABEL_SCALE_STEP).coerceAtLeast(smallest)
    return scale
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
