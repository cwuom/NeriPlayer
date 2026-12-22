package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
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
private val ThumbInset = 4.dp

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
    val track = if (NeriDesign.isClean) MaterialTheme.colorScheme.onSurface.copy(alpha = CLEAN_TRACK_ALPHA) else container
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(RowHeight)
            .graphicsLayer { alpha = if (enabled) 1f else DISABLED_ROW_ALPHA }
            .clip(NeriDesign.tokens.controlShape)
            .background(track)
    ) {
        SlidingThumb(labels.size, selectedIndex)
        Row(Modifier.fillMaxSize().selectableGroup()) {
            labels.forEachIndexed { index, label ->
                KaraokeSegment(label, selected = index == selectedIndex, compact = labels.size > WIDE_LABEL_LIMIT, enabled) {
                    context.performHapticFeedback(HapticFeedbackEffect.Tick)
                    onSelect(index)
                }
            }
        }
    }
}

@Composable
private fun BoxScope.SlidingThumb(count: Int, selectedIndex: Int) {
    // 比外框小一档的圆角，和外框之间的间隙才处处一样宽
    val shape = NeriDesign.tokens.chipShape
    val clean = NeriDesign.isClean
    val towardsEnd = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    // 变成“都不符合”时底块留在原处淡出，而不是滑到别处
    var lastIndex by remember { mutableIntStateOf(selectedIndex.coerceAtLeast(0)) }
    if (selectedIndex >= 0) lastIndex = selectedIndex
    val position by animateFloatAsState(lastIndex.toFloat(), NeriMotion.snappy(), label = "karaoke_segment")
    val presence by animateFloatAsState(if (selectedIndex >= 0) 1f else 0f, label = "karaoke_segment_presence")
    Box(
        modifier = Modifier
            .align(Alignment.CenterStart)
            .fillMaxHeight()
            .fillMaxWidth(1f / count)
            .graphicsLayer {
                translationX = position * size.width * towardsEnd
                alpha = presence
            }
            .padding(ThumbInset)
            .shadow(if (clean) 1.dp else 0.dp, shape)
            .background(if (clean) cleanSegmentThumbColor() else MaterialTheme.colorScheme.secondary, shape)
    )
}

@Composable
private fun RowScope.KaraokeSegment(
    label: String,
    selected: Boolean,
    compact: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val content by animateColorAsState(segmentContentColor(selected), label = "karaoke_segment_text")
    CompositionLocalProvider(LocalContentColor provides content) {
        // 整格都能点，按下的遮罩只画在和选中底块一样大小、一样圆角的范围里
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .selectable(selected, interaction, indication = null, enabled = enabled, role = Role.RadioButton, onClick = onClick)
                .padding(ThumbInset)
                .clip(NeriDesign.tokens.chipShape)
                .indication(interaction, LocalIndication.current),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun segmentContentColor(selected: Boolean): Color {
    val colors = MaterialTheme.colorScheme
    return when {
        !selected -> colors.onSurfaceVariant
        NeriDesign.isClean -> colors.onSurface
        else -> colors.onSecondary
    }
}
