package moe.ouom.neriplayer.ui.screen.tab.settings.update

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.core.update.AppUpdateNoteSection
import moe.ouom.neriplayer.core.update.AppUpdateNotes
import moe.ouom.neriplayer.ui.screen.tab.settings.component.settingsItemClickable
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role

/** 先给出摘要和未列出的条数，完整日志按需展开，长日志不会把操作按钮挤出屏幕 */
@Composable
internal fun AppUpdateReleaseNotes(notes: String) {
    val sections = remember(notes) { AppUpdateNotes.parse(notes) }
    val summary = remember(sections) { AppUpdateNotes.summarize(sections) }
    if (sections.isEmpty()) return
    var expanded by rememberSaveable(notes) { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
        Text(
            text = stringResource(R.string.app_update_notes_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (!expanded) {
            summary.lines.forEach { AppUpdateNoteBullet(it) }
            if (summary.hiddenCount > 0) {
                Text(
                    text = pluralStringResource(R.plurals.app_update_notes_more, summary.hiddenCount, summary.hiddenCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // 与圆点（5dp）加间距（10dp）后的正文对齐
                    modifier = Modifier.padding(start = 15.dp)
                )
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                sections.forEach { AppUpdateNoteSectionView(it) }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .settingsItemClickable { expanded = !expanded }
                .semantics { role = Role.Button }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = stringResource(if (expanded) R.string.app_update_notes_collapse else R.string.app_update_notes_expand),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun AppUpdateNoteSectionView(section: AppUpdateNoteSection) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (section.title.isNotBlank()) {
            Text(
                text = section.title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        section.items.forEach { AppUpdateNoteBullet(it.text) }
    }
}

@Composable
private fun AppUpdateNoteBullet(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            modifier = Modifier
                .padding(top = 8.dp)
                .size(5.dp)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.7f), CircleShape)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
    }
}
