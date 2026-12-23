package moe.ouom.neriplayer.ui.screen.mod.trace

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.control.FilterChip
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.mod.ModTag
import moe.ouom.neriplayer.ui.screen.mod.create.CARD
import moe.ouom.neriplayer.ui.screen.mod.create.pressable
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 三个最要紧的数字和连接过的网站，点数字就只看那一类 */
@Composable
internal fun ModTraceOverview(summary: ModTraceSummary, state: ModTraceState) = Column(
    Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)
) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ModTraceTile(summary.sites.size, CoreCommonR.string.mod_trace_sites, ModTraceFilter.Network, state, Modifier.weight(1f))
        ModTraceTile(summary.changes, CoreCommonR.string.mod_trace_changes, ModTraceFilter.Changes, state, Modifier.weight(1f))
        ModTraceTile(summary.refused, CoreCommonR.string.mod_trace_refused, ModTraceFilter.Refused, state, Modifier.weight(1f))
    }
    if (summary.sites.isNotEmpty()) ModTraceSites(summary.sites)
    Text(
        stringResource(CoreCommonR.string.mod_trace_note), Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun ModTraceTile(number: Int, label: Int, filter: ModTraceFilter, state: ModTraceState, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val chosen = state.filter == filter
    val alarming = filter == ModTraceFilter.Refused && number > 0
    val background by animateColorAsState(if (chosen) colors.secondaryContainer else colors.surfaceContainerLow, NeriMotion.smooth(), label = "mod-trace-tile")
    Surface(modifier.pressable(CARD) { state.toggle(filter) }.semantics { selected = chosen }, CARD, background) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text("$number", style = MaterialTheme.typography.headlineSmall, color = numberColor(alarming, chosen))
            Text(
                stringResource(label), style = MaterialTheme.typography.labelMedium,
                color = if (chosen) colors.onSecondaryContainer else colors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun numberColor(alarming: Boolean, chosen: Boolean): Color = with(MaterialTheme.colorScheme) {
    if (alarming) error else if (chosen) onSecondaryContainer else onSurface
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModTraceSites(sites: List<Pair<String, Int>>) = FlowRow(
    Modifier.padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)
) {
    sites.take(SHOWN_SITES).forEach { (host, count) -> ModTag(if (count == 0) host else "$host  $count") }
    if (sites.size > SHOWN_SITES) ModTag(stringResource(CoreCommonR.string.mod_trace_more_sites, sites.size - SHOWN_SITES))
}

/** 只列出有记录的几类 */
@Composable
internal fun ModTraceFilters(present: List<ModTraceFilter>, state: ModTraceState) = Column {
    MiuixSettingsTextField(
        state.query, { state.query = it }, Modifier.fillMaxWidth(), singleLine = true,
        placeholder = { Text(stringResource(CoreCommonR.string.mod_trace_search)) },
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        trailingIcon = if (state.query.isEmpty()) null else ({
            HapticIconButton({ state.query = "" }) { Icon(Icons.Outlined.Close, stringResource(CoreCommonR.string.settings_search_clear_query)) }
        })
    )
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        present.forEach { filter ->
            FilterChip(state.filter == filter, { state.toggle(filter) }, { Text(stringResource(filter.title)) })
        }
    }
}

private const val SHOWN_SITES = 6
