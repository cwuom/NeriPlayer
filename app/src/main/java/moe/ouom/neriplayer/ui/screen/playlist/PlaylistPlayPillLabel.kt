package moe.ouom.neriplayer.ui.screen.playlist

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.MultiContentMeasurePolicy
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.material3.Text
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR

/** active 表示当前不是歌单原顺序，按钮高亮提醒 */
internal class PlaylistSortAction(
    val contentDescription: String,
    val active: Boolean,
    val onClick: () -> Unit
)

internal fun playlistCompactPlayLabelRes(shuffleEnabled: Boolean): Int = if (shuffleEnabled) {
    AppR.string.playlist_play_compact_shuffle
} else {
    CoreCommonR.string.player_play
}

/**
 * 宽度够时显示完整标签，不够时换短标签
 *
 * 两个标签都参与组合，只摆放其中一个；标签本身对读屏隐藏，
 * 读屏始终只读按钮上的完整描述，不会读到未摆放的那个
 */
@Composable
internal fun PlaylistAdaptiveLabel(label: String, compactLabel: String, style: TextStyle, color: Color) {
    Layout(
        contents = listOf(
            { Text(label, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = HiddenLabelSemantics) },
            { Text(compactLabel, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = HiddenLabelSemantics) }
        ),
        measurePolicy = PlaylistAdaptiveLabelMeasurePolicy
    )
}

private val HiddenLabelSemantics = Modifier.semantics { hideFromAccessibility() }

private object PlaylistAdaptiveLabelMeasurePolicy : MultiContentMeasurePolicy {
    override fun MeasureScope.measure(measurables: List<List<Measurable>>, constraints: Constraints): MeasureResult {
        val (full, compact) = measurables.map { it.single() }
        val useFull = full.maxIntrinsicWidth(constraints.maxHeight) <= constraints.maxWidth
        val placeable = (if (useFull) full else compact).measure(constraints.copy(minWidth = 0))
        return layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
    }

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<List<IntrinsicMeasurable>>, height: Int): Int =
        measurables[0].single().maxIntrinsicWidth(height)

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<List<IntrinsicMeasurable>>, height: Int): Int =
        measurables[1].single().maxIntrinsicWidth(height)

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<List<IntrinsicMeasurable>>, width: Int): Int =
        measurables[0].single().minIntrinsicHeight(width)

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<List<IntrinsicMeasurable>>, width: Int): Int =
        measurables[0].single().maxIntrinsicHeight(width)
}
