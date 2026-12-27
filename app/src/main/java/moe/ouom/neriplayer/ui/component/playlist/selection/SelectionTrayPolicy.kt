package moe.ouom.neriplayer.ui.component.playlist.selection

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.coerceAtLeast
import moe.ouom.neriplayer.ui.component.common.segmentedLabelScale

internal const val SELECTION_TRAY_COVERS = 3

internal val SelectionTrayMaxWidth = 440.dp
internal val SelectionTrayEdge = 8.dp
internal val SelectionTrayButtonGap = 8.dp
internal val SelectionTrayButtonPadding = 16.dp
internal val SelectionTrayIconSize = 20.dp
internal val SelectionTrayIconGap = 6.dp
internal val SelectionCoverSize = 40.dp
internal val SelectionCoverStep = 14.dp
internal val SelectionCoverStart = 6.dp
private val CoverStackWidth = SelectionCoverSize + SelectionCoverStep * (SELECTION_TRAY_COVERS - 1)
private val CoverStackGap = 12.dp

/** 托盘里放得下哪些东西 */
internal data class SelectionTrayPlan(val showCovers: Boolean, val showIcons: Boolean, val labelScale: Float) {
    /** 文字宽 [label] 的按钮至少要多宽 */
    fun buttonWidth(label: Dp): Dp =
        SelectionTrayButtonPadding * 2 + label * labelScale + if (showIcons) SelectionTrayIconSize + SelectionTrayIconGap else 0.dp
}

/**
 * 窄屏和长文字的语言放不下时，先去掉图标，再去掉封面，最后两个按钮的字一起缩小。文字不截断
 *
 * [labels] 是两个按钮的文字一共多宽
 */
internal fun planSelectionTray(available: Dp, labels: Dp): SelectionTrayPlan {
    val bare = SelectionTrayEdge * 2 + SelectionTrayButtonPadding * 4 + SelectionTrayButtonGap
    val covers = SelectionCoverStart + CoverStackWidth + CoverStackGap
    val icons = (SelectionTrayIconSize + SelectionTrayIconGap) * 2
    val spare = available - bare - labels
    return when {
        spare >= covers + icons -> SelectionTrayPlan(showCovers = true, showIcons = true, labelScale = 1f)
        spare >= covers -> SelectionTrayPlan(showCovers = true, showIcons = false, labelScale = 1f)
        else -> SelectionTrayPlan(
            showCovers = false,
            showIcons = spare >= icons,
            labelScale = segmentedLabelScale(labels, (available - bare).coerceAtLeast(1.dp))
        )
    }
}

/** 记住歌是按什么先后选中的，托盘上的封面后选的在前 */
internal class SelectionTickOrder {
    private var keys = emptyList<String>()

    /** 返回最后选中的几首，越靠后越新。一次选中很多首时按它们在 [selected] 里的先后 */
    fun <T> latest(selected: List<T>, count: Int = SELECTION_TRAY_COVERS, keyOf: (T) -> String): List<T> {
        val byKey = LinkedHashMap<String, T>(selected.size * 2)
        selected.forEach { byKey[keyOf(it)] = it }
        val kept = keys.filterTo(LinkedHashSet()) { it in byKey }
        keys = kept.toList() + byKey.keys.filterNot(kept::contains)
        return keys.takeLast(count).map(byKey::getValue)
    }
}
