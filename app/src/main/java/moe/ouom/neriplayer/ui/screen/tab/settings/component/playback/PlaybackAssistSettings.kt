package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.FastForward
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository
import moe.ouom.neriplayer.data.settings.playback.TrackInsightSourcePolicy
import moe.ouom.neriplayer.ui.component.insight.titleRes
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecSwitchItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton

@Composable
internal fun BiliSponsorBlockSetting(
    repository: AutoSettingsRepository,
    highlightTargetId: String?,
    highlightPulse: Int,
    onHighlightFinished: (() -> Unit)?
) {
    val scope = rememberCoroutineScope()
    val enabled by repository.biliSponsorBlockEnabledFlow.collectAsState(initial = false)
    val change = { value: Boolean ->
        scope.launch { repository.setBiliSponsorBlockEnabled(value) }
        Unit
    }
    PlaybackSwitchItem(
        setting = AutoSettingsMetadata.requireSetting(AutoSettingsKeys.BILI_SPONSOR_BLOCK_ENABLED),
        checked = enabled,
        icon = {
            Icon(
                imageVector = Icons.Outlined.FastForward,
                contentDescription = stringResource(CoreCommonR.string.settings_bili_sponsor_block),
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.onSurface
            )
        },
        onToggle = { change(!enabled) },
        onCheckedChange = change,
        highlightTargetId = highlightTargetId,
        highlightPulse = highlightPulse,
        onHighlightFinished = onHighlightFinished
    )
}

/** 高潮标记、情绪识别与它们的来源；两项都关闭时来源不可选。 */
@Composable
internal fun TrackInsightSettings(
    highlightTargetId: String?,
    highlightPulse: Int,
    onHighlightFinished: (() -> Unit)?
) {
    val repository = rememberAutoSettingSpecRepository()
    val schema = AutoSettingsSchema.playback
    val chorus by remember(repository) { repository.flow(schema.trackChorusEnabled) }
        .collectAsState(schema.trackChorusEnabled.defaultValue)
    val mood by remember(repository) { repository.flow(schema.trackMoodEnabled) }
        .collectAsState(schema.trackMoodEnabled.defaultValue)
    val storedSource by remember(repository) { repository.flow(schema.trackInsightSource) }
        .collectAsState(schema.trackInsightSource.defaultValue)
    val source = TrackInsightSourcePolicy.fromStorage(storedSource)
    val scope = rememberCoroutineScope()
    var choosing by remember { mutableStateOf(false) }

    listOf(schema.trackChorusEnabled, schema.trackMoodEnabled).forEach { setting ->
        AutoSettingSpecSwitchItem(
            setting = setting,
            repository = repository,
            highlightTargetId = highlightTargetId,
            highlightPulse = highlightPulse,
            onHighlightFinished = onHighlightFinished
        )
    }
    AutoSettingSpecListItem(
        setting = schema.trackInsightSource,
        enabled = chorus || mood,
        supportingContent = { Text(stringResource(source.titleRes())) },
        trailingContent = {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        highlightTargetId = highlightTargetId,
        highlightPulse = highlightPulse,
        onHighlightFinished = onHighlightFinished,
        onClick = { choosing = true }
    )
    if (choosing) {
        TrackInsightSourceDialog(source, onDismiss = { choosing = false }) { option ->
            scope.launch { repository.set(schema.trackInsightSource, option.storageKey) }
            choosing = false
        }
    }
}

@Composable
private fun TrackInsightSourceDialog(
    selected: InsightSource,
    onDismiss: () -> Unit,
    onSelect: (InsightSource) -> Unit
) {
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreCommonR.string.settings_track_insight_source)) },
        text = {
            ScrollableDialogColumn {
                Text(
                    stringResource(CoreCommonR.string.settings_track_insight_source_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                InsightSource.entries.forEach { option ->
                    MiuixSettingsChoiceRow(
                        title = stringResource(option.titleRes()),
                        subtitle = stringResource(option.descriptionRes()),
                        selected = option == selected,
                        onClick = { onSelect(option) }
                    )
                }
            }
        },
        confirmButton = {
            MiuixSettingsTextButton(
                onClick = onDismiss,
                text = { Text(stringResource(CoreCommonR.string.action_close)) }
            )
        }
    )
}

private fun InsightSource.descriptionRes(): Int = when (this) {
    InsightSource.Netease -> CoreCommonR.string.settings_track_insight_source_netease_desc
    InsightSource.Local -> CoreCommonR.string.settings_track_insight_source_local_desc
}
