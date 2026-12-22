package moe.ouom.neriplayer.ui.screen.playlist

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring

private val SegmentPadding = 4.dp
private val SegmentGap = 4.dp

/**
 * 分段选择器：选中指示条用弹簧动画滑到目标位置，文字颜色同步渐变
 *
 * 指示条直接画在容器背景上，不额外测量，切换时只重绘不重新布局
 */
@Composable
internal fun PlaylistSegmentedToggle(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val indicatorColor = scheme.primary
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val position by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
        label = "segment-indicator"
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(scheme.surfaceContainerHighest)
            .drawBehind {
                val pad = SegmentPadding.toPx()
                val gap = SegmentGap.toPx()
                val count = labels.size.coerceAtLeast(1)
                val segment = (size.width - pad * 2 - gap * (count - 1)) / count
                val start = pad + position * (segment + gap)
                val x = if (rtl) size.width - start - segment else start
                drawRoundRect(
                    color = indicatorColor,
                    topLeft = Offset(x, pad),
                    size = Size(segment, size.height - pad * 2),
                    cornerRadius = CornerRadius(10.dp.toPx())
                )
            }
            .padding(SegmentPadding)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(SegmentGap)
    ) {
        labels.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            val textColor by animateColorAsState(
                targetValue = if (selected) scheme.onPrimary else scheme.onSurfaceVariant,
                animationSpec = tween(220),
                label = "segment-text"
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .selectable(selected = selected, role = Role.RadioButton) {
                        if (!selected) {
                            context.performHapticFeedback()
                            onSelect(index)
                        }
                    }
                    .padding(vertical = 10.dp, horizontal = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                // 方向文案随排序字段变化，交叉淡入避免文字突变
                Crossfade(targetState = label, animationSpec = tween(180), label = "segment-label") { text ->
                    Text(
                        text = text,
                        style = MaterialTheme.typography.labelLarge,
                        color = textColor,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
