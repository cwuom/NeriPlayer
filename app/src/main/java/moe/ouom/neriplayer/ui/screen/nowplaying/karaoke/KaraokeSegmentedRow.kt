package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.component.common.cleanSegmentThumbColor
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion

private const val DISABLED_ROW_ALPHA = 0.45f
private const val WIDE_LABEL_LIMIT = 4
private const val CLEAN_TRACK_ALPHA = 0.06f
private val RowHeight = 48.dp
private val IndicatorInset = 4.dp

/** 等宽分段选择，选中底块会滑过去；selectedIndex 为 -1 表示当前不符合任何一项 */
@Composable
internal fun KaraokeSegmentedRow(
    labels: List<String>,
    selectedIndex: Int,
    container: Color,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val shape = NeriDesign.tokens.controlShape
    // 变成“都不符合”时底块留在原处淡出，而不是滑到别处
    var lastIndex by remember { mutableIntStateOf(selectedIndex.coerceAtLeast(0)) }
    if (selectedIndex >= 0) lastIndex = selectedIndex
    val position by animateFloatAsState(lastIndex.toFloat(), NeriMotion.snappy(), label = "karaoke_segment")
    val presence by animateFloatAsState(if (selectedIndex >= 0) 1f else 0f, label = "karaoke_segment_presence")
    val clean = NeriDesign.isClean
    val indicator = if (clean) cleanSegmentThumbColor() else colors.secondaryContainer
    val track = if (clean) colors.onSurface.copy(alpha = CLEAN_TRACK_ALPHA) else container
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(RowHeight)
            .graphicsLayer { alpha = if (enabled) 1f else DISABLED_ROW_ALPHA }
            .clip(shape)
            .background(track)
            .drawBehind {
                val inset = IndicatorInset.toPx()
                val segment = size.width / labels.size
                val slot = if (layoutDirection == LayoutDirection.Ltr) position else labels.size - 1 - position
                val outline = shape.createOutline(Size(segment - 2 * inset, size.height - 2 * inset), layoutDirection, this)
                translate(slot * segment + inset, inset) { drawOutline(outline, indicator, alpha = presence) }
            }
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        labels.forEachIndexed { index, label ->
            KaraokeSegment(label, selected = index == selectedIndex, compact = labels.size > WIDE_LABEL_LIMIT, enabled) {
                context.performHapticFeedback(HapticFeedbackEffect.Tick)
                onSelect(index)
            }
        }
    }
}

@Composable
private fun RowScope.KaraokeSegment(
    label: String,
    selected: Boolean,
    compact: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val content by animateColorAsState(
        when {
            !selected -> colors.onSurfaceVariant
            NeriDesign.isClean -> colors.onSurface
            else -> colors.onSecondaryContainer
        },
        label = "karaoke_segment_text"
    )
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
