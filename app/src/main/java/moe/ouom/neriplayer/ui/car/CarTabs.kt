package moe.ouom.neriplayer.ui.car

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.tv.component.TvIconButton
import moe.ouom.neriplayer.ui.tv.component.TvLine
import moe.ouom.neriplayer.ui.tv.component.TvMetrics
import moe.ouom.neriplayer.ui.tv.component.TvSelectOnFocus
import moe.ouom.neriplayer.ui.tv.component.TvSurface
import moe.ouom.neriplayer.ui.tv.component.TvSurfaceDefaults
import moe.ouom.neriplayer.ui.tv.component.TvText
import moe.ouom.neriplayer.ui.tv.shell.TvSection

private val TabHeight = 60.dp

/** 宽度够时图标和字排成一行，不够就叠起来，不让字被截断 */
private val InlineTabWidth = 128.dp

/** 四个大按钮平分整行；进了下一级时左边多出返回键，很多车机没有实体返回键 */
@Composable
internal fun CarTabs(
    section: TvSection?,
    canGoBack: Boolean,
    requester: FocusRequester,
    onBack: () -> Unit,
    onSelect: (TvSection) -> Unit,
    movedByUser: () -> Boolean,
    modifier: Modifier = Modifier
) = Row(
    modifier = modifier.fillMaxWidth().focusRequester(requester).focusGroup().padding(horizontal = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp)
) {
    val selected = remember { FocusRequester() }
    if (canGoBack) TvIconButton(
        Icons.AutoMirrored.Rounded.ArrowBack, stringResource(CoreCommonR.string.action_back), onBack, size = TabHeight
    )
    BoxWithConstraints(Modifier.weight(1f)) {
        val inline = maxWidth / TvSection.entries.size >= InlineTabWidth
        // 用旋钮或方向键从内容回到这一排时，先停在当前栏目上
        val entry = Modifier.focusProperties { onEnter = { if (section != null) selected.requestFocus() } }.focusGroup()
        Row(entry, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TvSection.entries.forEach {
                val current = it == section
                CarTab(it, current, inline, (if (current) Modifier.focusRequester(selected) else Modifier).weight(1f), movedByUser) { onSelect(it) }
            }
        }
    }
}

@Composable
private fun CarTab(
    section: TvSection, current: Boolean, inline: Boolean, modifier: Modifier, movedByUser: () -> Boolean, onClick: () -> Unit
) = TvSurface(
    onClick = onClick,
    shape = TvMetrics.cardShape,
    modifier = modifier.height(TabHeight).semantics { selected = current },
    colors = if (current) TvSurfaceDefaults.selected() else TvSurfaceDefaults.quiet(),
    role = Role.Tab,
    focusedScale = 1.03f
) { focused ->
    TvSelectOnFocus(focused, current) { if (movedByUser()) onClick() }
    val tint = if (current && !focused) MaterialTheme.colorScheme.primary else LocalContentColor.current
    val label = stringResource(section.labelRes)
    if (inline) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(section.icon, contentDescription = null, tint = tint, modifier = Modifier.size(26.dp))
            TvLine(label, TvText.title)
        }
    } else {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(section.icon, contentDescription = null, tint = tint, modifier = Modifier.size(26.dp))
            TvLine(label, TvText.label)
        }
    }
}
