package moe.ouom.neriplayer.ui.component.status

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.haptic.HapticButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton

internal class PanelAction(val label: String, val onClick: () -> Unit)

/** 一块区域没有内容时的说明：发生了什么、为什么，以及现在能做什么 */
@Composable
internal fun ContentStatePanel(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    message: String? = null,
    primary: PanelAction? = null,
    secondary: PanelAction? = null
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier.size(64.dp).background(colors.surfaceContainerHigh, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp), tint = colors.onSurfaceVariant)
        }
        Text(
            title,
            modifier = Modifier.padding(top = 18.dp).widthIn(max = 360.dp),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
        if (message != null) {
            Text(
                message,
                modifier = Modifier.padding(top = 6.dp).widthIn(max = 360.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        PanelActions(primary, secondary)
    }
}

@Composable
private fun PanelActions(primary: PanelAction?, secondary: PanelAction?) {
    if (primary == null && secondary == null) return
    // 英文按钮较长，放不下时换行，不挤成省略号
    FlowRow(
        modifier = Modifier.padding(top = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        primary?.let { HapticButton(onClick = it.onClick) { Text(it.label) } }
        secondary?.let { HapticTextButton(onClick = it.onClick) { Text(it.label) } }
    }
}
