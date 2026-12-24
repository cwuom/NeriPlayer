package moe.ouom.neriplayer.ui.screen.mod.trace

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.ForkRight
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.trace.TraceEntry
import moe.ouom.neriplayer.mod.trace.TraceKind
import moe.ouom.neriplayer.mod.trace.TraceResult
import moe.ouom.neriplayer.ui.screen.mod.ModIconTile
import moe.ouom.neriplayer.ui.screen.mod.ModTag
import moe.ouom.neriplayer.ui.screen.mod.modPermissionIcon
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 同一天的几条连成一组，头尾是大圆角。点开看详情，再点收起 */
@Composable
internal fun ModTraceRow(entry: TraceEntry, text: ModTraceText, place: ModTracePlace, open: Boolean, onToggle: () -> Unit) = Surface(
    Modifier.fillMaxWidth(), place.shape, MaterialTheme.colorScheme.surfaceContainerLow
) {
    val label = stringResource(if (open) CoreCommonR.string.mod_trace_collapse else CoreCommonR.string.mod_trace_expand)
    Column(Modifier.clickable(onClickLabel = label, role = Role.Button, onClick = onToggle)) {
        ModTraceLine(entry, text, open)
        AnimatedVisibility(
            open, enter = expandVertically(NeriMotion.smooth()) + fadeIn(NeriMotion.smooth()),
            exit = shrinkVertically(NeriMotion.smooth()) + fadeOut(NeriMotion.smooth())
        ) { ModTraceDetails(entry, text) }
    }
}

@Composable
private fun ModTraceLine(entry: TraceEntry, text: ModTraceText, open: Boolean) = Row(
    Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 14.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)
) {
    val colors = MaterialTheme.colorScheme
    val refused = entry.result == TraceResult.Refused
    val problem = remember(entry, text) { text.problem(entry) }
    ModIconTile(modTraceIcon(entry), 38.dp, warning = refused)
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            remember(entry, text) { text.title(entry) }, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface,
            maxLines = 2, overflow = TextOverflow.Ellipsis
        )
        if (problem != null) Text(problem, style = MaterialTheme.typography.bodySmall, color = if (refused) colors.error else colors.onSurface)
        Text(remember(entry, text) { text.detail(entry) }, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        text.result(entry)?.let { ModTag(it, warning = refused) }
        if (entry.count > 1) ModTag(stringResource(CoreCommonR.string.mod_trace_times, entry.count))
        if (entry.trial) ModTag(stringResource(CoreCommonR.string.mod_trace_trial))
    }
    val turn by animateFloatAsState(if (open) 180f else 0f, NeriMotion.smooth(), label = "mod-trace-turn")
    Icon(
        Icons.Outlined.ExpandMore, contentDescription = null, Modifier.size(20.dp).graphicsLayer { rotationZ = turn }, tint = colors.onSurfaceVariant
    )
}

@Composable
private fun ModTraceDetails(entry: TraceEntry, text: ModTraceText) = Column(
    Modifier.fillMaxWidth().padding(start = 66.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)
) {
    val fields = remember(entry, text) { text.fields(entry) }
    fields.forEach { (label, value) ->
        Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                stringResource(label), Modifier.width(84.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                value, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                fontFamily = if (label == CoreCommonR.string.mod_trace_label_name) FontFamily.Monospace else null
            )
        }
    }
}

private fun modTraceIcon(entry: TraceEntry): ImageVector = when (entry.kind) {
    TraceKind.Event -> Icons.Outlined.Campaign
    TraceKind.Host -> Icons.Outlined.Public
    TraceKind.Media -> Icons.Outlined.MusicNote
    else -> entry.permission?.let(ModPermission::find)?.let(::modPermissionIcon) ?: when (entry.kind) {
        TraceKind.App -> Icons.Outlined.Tune
        TraceKind.Call -> Icons.Outlined.ForkRight
        else -> Icons.Outlined.Extension
    }
}

/** 在一组里的位置，决定哪几个角是圆的 */
internal enum class ModTracePlace(top: Int, bottom: Int) {
    Only(LARGE, LARGE), First(LARGE, SMALL), Middle(SMALL, SMALL), Last(SMALL, LARGE);

    val shape = RoundedCornerShape(topStart = top.dp, topEnd = top.dp, bottomStart = bottom.dp, bottomEnd = bottom.dp)

    companion object {
        fun of(first: Boolean, last: Boolean): ModTracePlace = when {
            first && last -> Only
            first -> First
            last -> Last
            else -> Middle
        }
    }
}

private const val LARGE = 20
private const val SMALL = 5
