package moe.ouom.neriplayer.ui.component.common

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriDesign

private val ButtonLabelPadding = 6.dp

/**
 * A few equal choices in one row: M3 segmented buttons, or the clean sliding capsule.
 * When not [enabled], taps do nothing and screen readers say so.
 */
@Composable
internal fun NeriSegmentedTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    if (labels.isEmpty()) return
    val current = selectedIndex.coerceIn(labels.indices)
    if (NeriDesign.isClean) {
        CleanSegmentedTabs(
            labels = labels,
            selectedIndex = current,
            onSelected = onSelected,
            modifier = modifier,
            maxFixedItems = labels.size,
            enabled = enabled
        )
        return
    }
    MaterialSegmentedTabs(labels, current, onSelected, modifier, enabled)
}

@Composable
private fun MaterialSegmentedTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier,
    enabled: Boolean
) {
    val context = LocalContext.current
    val widest = rememberWidestLabel(labels)
    SingleChoiceSegmentedButtonRow(modifier = modifier.fillMaxWidth()) {
        labels.forEachIndexed { index, label ->
            SegmentedButton(
                selected = index == selectedIndex,
                onClick = {
                    if (index != selectedIndex) {
                        context.performHapticFeedback()
                        onSelected(index)
                    }
                },
                enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(index = index, count = labels.size),
                contentPadding = PaddingValues(horizontal = ButtonLabelPadding),
                icon = {}
            ) {
                Text(
                    text = label,
                    modifier = Modifier.shrinkToFit(widest),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * 整排标签按最长的那个一起缩小。宽度到测量时才知道，用缩放而不是 BoxWithConstraints 换字号：
 * 设置页会把分段按钮放进要预先量高度的列表项里，那种布局不支持 BoxWithConstraints
 */
private fun Modifier.shrinkToFit(widest: Dp): Modifier = layout { measurable, constraints ->
    if (!constraints.hasBoundedWidth) {
        val placeable = measurable.measure(constraints)
        return@layout layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
    val scale = segmentedLabelScale(widest, constraints.maxWidth.toDp())
    // 按钮会按缩小后的高度限制标签，照着量会切掉字的下半截
    val placeable = measurable.measure(Constraints(maxWidth = (constraints.maxWidth / scale).toInt()))
    layout((placeable.width * scale).roundToInt(), (placeable.height * scale).roundToInt()) {
        placeable.placeWithLayer(0, 0) {
            scaleX = scale
            scaleY = scale
            transformOrigin = TransformOrigin(0f, 0f)
        }
    }
}
