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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR

/** [extra] 接在 [text] 后面，放不下就整段不显示。里面的数字截掉一半会让人看错 */
@Composable
internal fun SongDownloadSubtitle(
    text: String,
    downloaded: Boolean,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    contentDescription: String? = null,
    extra: String? = null
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val room = Modifier.weight(1f, fill = false)
        if (extra == null) SubtitleText(text, color, room) else Row(room) {
            SubtitleText(text, color)
            SubtitleText(extra, color, Modifier.hiddenUnlessItFits())
        }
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
    text = text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = color, modifier = modifier
)

/** 宽度不够时不占位置，读屏仍然读得到 */
private fun Modifier.hiddenUnlessItFits() = layout { measurable, constraints ->
    val whole = measurable.measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity))
    if (whole.width > constraints.maxWidth) layout(0, 0) {} else layout(whole.width, whole.height) { whole.place(0, 0) }
}
