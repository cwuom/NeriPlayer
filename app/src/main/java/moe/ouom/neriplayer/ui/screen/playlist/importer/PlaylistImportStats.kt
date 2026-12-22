package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import moe.ouom.neriplayer.ui.component.control.neriRipple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.component.common.RollingText
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportFilter
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportSummary

/** 按来源着色的比例条：匹配时随结果一段段长出来，筛选时突出对应的那一段 */
@Composable
internal fun ImportDistributionBar(
    summary: PlaylistImportSummary,
    filter: PlaylistImportFilter,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val total = summary.total.coerceAtLeast(1).toFloat()
    val segments = listOf(
        barSegment(summary.neteaseFound / total, ImportNeteaseColor, filter, PlaylistImportFilter.NETEASE),
        barSegment(summary.bilibiliFound / total, ImportBilibiliColor, filter, PlaylistImportFilter.BILIBILI),
        barSegment(
            summary.unmatched / total,
            colors.onSurfaceVariant.copy(alpha = 0.45f),
            filter,
            PlaylistImportFilter.UNMATCHED
        )
    )
    val track = colors.onSurface.copy(alpha = 0.07f)
    Canvas(modifier = modifier.fillMaxWidth().height(8.dp).clip(CircleShape)) {
        drawRect(track)
        val gap = 2.dp.toPx()
        var start = 0f
        segments.forEach { (fraction, color) ->
            val width = size.width * fraction.value
            if (width > 0.5f) {
                drawRect(color.value, Offset(start, 0f), Size((width - gap).coerceAtLeast(1f), size.height))
            }
            start += width
        }
    }
}

@Composable
private fun barSegment(
    share: Float,
    tone: Color,
    filter: PlaylistImportFilter,
    own: PlaylistImportFilter
): Pair<State<Float>, State<Color>> {
    val emphasized = filter == own || filter == PlaylistImportFilter.ALL || filter == PlaylistImportFilter.UNCERTAIN
    val fraction = animateFloatAsState(share, NeriMotion.smooth(), label = "playlist-import-bar-share")
    val color = animateColorAsState(
        targetValue = if (emphasized) tone else tone.copy(alpha = tone.alpha * 0.28f),
        label = "playlist-import-bar-tone"
    )
    return fraction to color
}

/** 来源统计块，点一下只看这一类，再点一下回到全部 */
@Composable
internal fun ImportSourceTile(
    count: Int,
    label: String,
    tint: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(20.dp)
    val container by animateFloatAsState(if (selected) 0.2f else 0.1f, label = "playlist-import-tile-container")
    val outline by animateFloatAsState(if (selected) 0.7f else 0f, label = "playlist-import-tile-outline")
    Column(
        modifier = modifier
            .importPressScale(interaction)
            .clip(shape)
            .background(tint.copy(alpha = container))
            .border(1.5.dp, tint.copy(alpha = outline), shape)
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = neriRipple(color = tint),
                role = Role.Button
            ) {
                context.performHapticFeedback(HapticFeedbackEffect.Tick)
                onClick()
            }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        RollingText(
            text = count.toString(),
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
            color = tint
        )
        StatLabel(label)
    }
}

/** 完成页的一格成绩 */
@Composable
internal fun ImportResultStat(value: Int, label: String, tint: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        RollingText(
            text = value.toString(),
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
            color = tint
        )
        StatLabel(label)
    }
}

@Composable
private fun StatLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}
