package moe.ouom.neriplayer.ui.component.download

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR

/** [extra] 里的每一段接在 [text] 后面，放不下就整段不显示。日期和数字截掉一半会让人看错 */
@Composable
internal fun SongDownloadSubtitle(
    text: String,
    downloaded: Boolean,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    contentDescription: String? = null,
    extra: List<String> = emptyList()
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val room = Modifier.weight(1f, fill = false)
        if (extra.isEmpty()) SubtitleText(text, color, room) else SubtitleParts(text, extra, color, room)
        if (downloaded) {
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.Outlined.DownloadDone,
                contentDescription = contentDescription ?: stringResource(CoreCommonR.string.downloaded),
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun SubtitleText(text: String, color: Color, modifier: Modifier = Modifier) = Text(
    text = text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = color, modifier = modifier.hiddenWhenCramped()
)

private val CrampedTextWidth = 32.dp

/** 前面的小标签占掉大半行时，剩下的地方只写得下一个省略号，这时干脆不写。本来就很短、写得完的照常写 */
internal fun Modifier.hiddenWhenCramped(): Modifier = layout { text, constraints ->
    val cramped = constraints.maxWidth < CrampedTextWidth.roundToPx() && constraints.maxWidth < text.maxIntrinsicWidth(constraints.maxHeight)
    if (cramped) return@layout layout(0, 0) {}
    val shown = text.measure(constraints)
    layout(shown.width, shown.height) { shown.placeRelative(0, 0) }
}

/** [text] 写不下时省略。[extra] 按顺序接在后面，每一段都完整显示，从第一段放不下的开始就不显示了 */
@Composable
private fun SubtitleParts(text: String, extra: List<String>, color: Color, modifier: Modifier) = Layout(
    content = { SubtitleText(text, color); extra.forEach { SubtitleText(it, color) } },
    modifier = modifier
) { parts, constraints ->
    val shown = mutableListOf(parts.first().measure(constraints.copy(minWidth = 0)))
    for (part in parts.drop(1)) {
        val whole = part.measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity))
        if (shown.sumOf { it.width } + whole.width > constraints.maxWidth) break
        shown += whole
    }
    layout(shown.sumOf { it.width }, shown.maxOf { it.height }) {
        shown.fold(0) { x, part -> part.placeRelative(x, 0); x + part.width }
    }
}
