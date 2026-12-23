package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.mod.page.ChipsBlock
import moe.ouom.neriplayer.mod.page.ModPageOption
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.mod.rememberModIcon
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 一排小圆角按钮，放不下时左右滑，或者写了 `wrap` 就换行 */
@Composable
internal fun PageChips(block: ChipsBlock, scene: PageScene) {
    val inset = LocalPageInset.current
    if (block.wrap) FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = inset), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)
    ) { block.options.forEach { PageChip(it, block, scene) } }
    else Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = inset), Arrangement.spacedBy(8.dp)
    ) { block.options.forEach { PageChip(it, block, scene) } }
}

@Composable
private fun PageChip(option: ModPageOption, block: ChipsBlock, scene: PageScene) {
    val context = LocalContext.current
    val picked = block.isPicked(option)
    val scheme = MaterialTheme.colorScheme
    val fill by animateColorAsState(if (picked) scheme.primaryContainer else scheme.onSurface.copy(alpha = 0.06f), NeriMotion.smooth(), label = "chip")
    val ink by animateColorAsState(if (picked) scheme.onPrimaryContainer else LocalContentColor.current, NeriMotion.smooth(), label = "chip-ink")
    Row(
        Modifier.clip(CircleShape).drawBehind { drawRect(fill) }.toggleable(picked, role = if (block.multiple) Role.Checkbox else Role.RadioButton) {
            context.performHapticFeedback()
            scene.page.change(block.key, block.toggled(option))
        }.heightIn(min = 36.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically
    ) {
        rememberModIcon(option.icon)?.let { Icon(it, contentDescription = null, Modifier.size(18.dp), tint = ink) }
        Text(option.title, color = ink, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}
