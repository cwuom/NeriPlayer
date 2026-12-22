package moe.ouom.neriplayer.ui.screen.tab.settings.audio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import androidx.compose.material3.Icon
import moe.ouom.neriplayer.ui.component.control.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.IOException
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CommonR
import moe.ouom.neriplayer.data.model.playback.effects.AutoEqImportResult
import moe.ouom.neriplayer.platform.autoeq.AutoEqEntry
import moe.ouom.neriplayer.platform.autoeq.AutoEqRepository
import moe.ouom.neriplayer.platform.autoeq.search
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.screen.tab.settings.component.settingsItemClickable
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField

@Composable
internal fun AutoEqSearchDialog(
    repository: AutoEqRepository,
    deviceName: String,
    onDismiss: () -> Unit,
    onApply: (AutoEqImportResult.Parametric) -> Unit
) {
    var query by rememberSaveable { mutableStateOf(deviceName) }
    var entries by remember { mutableStateOf<List<AutoEqEntry>?>(null) }
    var selection by remember { mutableStateOf<AutoEqEntry?>(null) }
    val selected = selection
    var preset by remember(selected) { mutableStateOf<AutoEqImportResult.Parametric?>(null) }
    var failed by remember(selected) { mutableStateOf(false) }
    var retry by remember(selected) { mutableIntStateOf(0) }
    val listState = key(query) { rememberLazyListState() }

    LaunchedEffect(selected, retry) {
        failed = false
        try {
            if (selected != null) {
                repository.preset(selected).collect { preset = it }
            } else if (entries == null) {
                repository.index().collect { entries = it }
            }
        } catch (_: IOException) {
            failed = true
        }
    }

    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(AppR.string.audio_effects_autoeq_search)) },
        text = {
            val index = entries
            val correction = preset
            when {
                failed -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    val error = if (selected == null) AppR.string.audio_effects_autoeq_index_error
                        else AppR.string.audio_effects_autoeq_preset_error
                    Text(stringResource(error))
                    MiuixSettingsTextButton(onClick = { retry++ }) { Text(stringResource(CommonR.string.action_retry)) }
                }
                selected != null && correction != null -> AutoEqSummary(selected, correction)
                selected == null && index != null -> AutoEqResults(
                    index, query, listState, onQuery = { query = it }, onSelect = { selection = it }
                )
                else -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
        },
        dismissButton = if (selected == null) null else {
            {
                MiuixSettingsTextButton(onClick = { selection = null }) {
                    Text(stringResource(CommonR.string.action_back))
                }
            }
        },
        confirmButton = {
            if (selected == null) {
                MiuixSettingsTextButton(onClick = onDismiss) { Text(stringResource(CommonR.string.action_cancel)) }
            } else {
                val correction = preset
                MiuixSettingsTextButton(onClick = { correction?.let(onApply) }, enabled = correction != null) {
                    Text(stringResource(CommonR.string.action_apply))
                }
            }
        }
    )
}

@Composable
private fun AutoEqResults(
    index: List<AutoEqEntry>,
    query: String,
    listState: LazyListState,
    onQuery: (String) -> Unit,
    onSelect: (AutoEqEntry) -> Unit
) {
    val focus = LocalFocusManager.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MiuixSettingsTextField(
            value = query,
            onValueChange = { onQuery(it) },
            singleLine = true,
            placeholder = { Text(stringResource(AppR.string.audio_effects_autoeq_hint)) },
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            trailingIcon = if (query.isEmpty()) null else {
                {
                    IconButton(onClick = { onQuery("") }) {
                        Icon(Icons.Outlined.Close, stringResource(CommonR.string.action_clear))
                    }
                }
            }
        )
        val matches = remember(index, query) { index.search(query) }
        if (matches.isEmpty()) {
            Text(stringResource(AppR.string.audio_effects_autoeq_empty))
        } else {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp), state = listState) {
                items(matches, key = { it.path }) { entry ->
                    ListItem(
                        headlineContent = { Text(entry.name) },
                        supportingContent = { Text(entry.source) },
                        trailingContent = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.settingsItemClickable {
                            focus.clearFocus()
                            onSelect(entry)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun AutoEqSummary(entry: AutoEqEntry, preset: AutoEqImportResult.Parametric) {
    ScrollableDialogColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(entry.name, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Text(entry.source)
        Text(
            stringResource(AppR.string.audio_effects_autoeq_summary, preset.bands.size, formatSignedDb(preset.preampDb)),
            color = MaterialTheme.colorScheme.primary
        )
        Text(stringResource(AppR.string.audio_effects_autoeq_replace), style = MaterialTheme.typography.bodySmall)
    }
}
