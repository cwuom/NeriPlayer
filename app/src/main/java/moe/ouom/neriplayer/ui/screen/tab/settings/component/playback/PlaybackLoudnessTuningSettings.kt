package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_LOUDNESS_MAX_BOOST_DB
import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB
import moe.ouom.neriplayer.data.model.playback.MAX_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB
import moe.ouom.neriplayer.data.model.playback.MIN_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB
import moe.ouom.neriplayer.data.model.playback.PLAYBACK_LOUDNESS_MAX_BOOST_DB_OPTIONS
import moe.ouom.neriplayer.data.model.playback.normalizePlaybackLoudnessSourceOffsetDb
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.settingsItemClickable
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSlider
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import kotlin.math.roundToInt

internal const val PLAYBACK_LOUDNESS_SOURCE_OFFSETS_TARGET_ID = "manual:playback_loudness_source_offsets"

// 与 Material 禁用内容的透明度一致; 两项只在响度均衡开启时生效, 关闭时整行变灰且不可点
private const val DISABLED_CONTENT_ALPHA = 0.38f

private fun Modifier.loudnessTuningEnabled(enabled: Boolean): Modifier =
    alpha(if (enabled) 1f else DISABLED_CONTENT_ALPHA)

@Composable
internal fun PlaybackLoudnessMaxBoostSetting(
    repository: AutoSettingsRepository,
    enabled: Boolean,
    highlightTargetId: String?,
    highlightPulse: Int,
    onHighlightFinished: (() -> Unit)?
) {
    val scope = rememberCoroutineScope()
    val selectedDb by repository.playbackLoudnessMaxBoostDbFlow.collectAsState(
        initial = DEFAULT_PLAYBACK_LOUDNESS_MAX_BOOST_DB
    )
    var showDialog by remember { mutableStateOf(false) }

    AutoSettingSpecListItem(
        setting = AutoSettingsSchema.playback.playbackLoudnessMaxBoostDb,
        modifier = Modifier.loudnessTuningEnabled(enabled),
        enabled = enabled,
        trailingContent = { Text(maxBoostLabel(selectedDb, markDefault = false)) },
        highlightTargetId = highlightTargetId,
        highlightPulse = highlightPulse,
        onHighlightFinished = onHighlightFinished,
        onClick = { showDialog = true }
    )

    if (!showDialog || !enabled) return

    MiuixSettingsDialog(
        onDismissRequest = { showDialog = false },
        title = { Text(stringResource(CoreCommonR.string.settings_playback_loudness_max_boost)) },
        text = {
            ScrollableDialogColumn {
                PLAYBACK_LOUDNESS_MAX_BOOST_DB_OPTIONS.forEach { db ->
                    MiuixSettingsChoiceRow(
                        title = maxBoostLabel(db, markDefault = true),
                        selected = db == selectedDb,
                        onClick = {
                            scope.launch { repository.setPlaybackLoudnessMaxBoostDb(db) }
                            showDialog = false
                        }
                    )
                }
            }
        },
        confirmButton = {
            MiuixSettingsTextButton(
                onClick = { showDialog = false },
                text = { Text(stringResource(CoreCommonR.string.action_close)) }
            )
        }
    )
}

@Composable
private fun maxBoostLabel(db: Int, markDefault: Boolean): String {
    val label = if (db == 0) {
        stringResource(CoreCommonR.string.settings_playback_loudness_max_boost_reduce_only)
    } else {
        formatLoudnessDb(db)
    }
    return if (markDefault && db == DEFAULT_PLAYBACK_LOUDNESS_MAX_BOOST_DB) {
        stringResource(CoreCommonR.string.settings_playback_loudness_max_boost_default_suffix, label)
    } else {
        label
    }
}

private class SourceOffsetRow(
    val titleRes: Int,
    val value: Int,
    val update: suspend (Int) -> Unit
)

@Composable
internal fun PlaybackLoudnessSourceOffsetsSetting(
    repository: AutoSettingsRepository,
    enabled: Boolean,
    highlightTargetId: String?,
    highlightPulse: Int,
    onHighlightFinished: (() -> Unit)?
) {
    val scope = rememberCoroutineScope()
    val default = DEFAULT_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB
    val netease by repository.playbackLoudnessOffsetNeteaseDbFlow.collectAsState(initial = default)
    val bilibili by repository.playbackLoudnessOffsetBilibiliDbFlow.collectAsState(initial = default)
    val youtubeMusic by repository.playbackLoudnessOffsetYoutubeMusicDbFlow.collectAsState(initial = default)
    val local by repository.playbackLoudnessOffsetLocalDbFlow.collectAsState(initial = default)
    val rows = listOf(
        SourceOffsetRow(
            CoreCommonR.string.settings_playback_loudness_offset_netease,
            netease,
            repository::setPlaybackLoudnessOffsetNeteaseDb
        ),
        SourceOffsetRow(
            CoreCommonR.string.settings_playback_loudness_offset_bilibili,
            bilibili,
            repository::setPlaybackLoudnessOffsetBilibiliDb
        ),
        SourceOffsetRow(
            CoreCommonR.string.settings_playback_loudness_offset_youtube_music,
            youtubeMusic,
            repository::setPlaybackLoudnessOffsetYoutubeMusicDb
        ),
        SourceOffsetRow(
            CoreCommonR.string.settings_playback_loudness_offset_local,
            local,
            repository::setPlaybackLoudnessOffsetLocalDb
        )
    )
    val adjustedCount = rows.count { it.value != default }
    var showDialog by remember { mutableStateOf(false) }
    val title = stringResource(CoreCommonR.string.settings_playback_loudness_source_offsets)

    ListItem(
        modifier = Modifier
            .loudnessTuningEnabled(enabled)
            .settingsHighlightTarget(
                targetId = PLAYBACK_LOUDNESS_SOURCE_OFFSETS_TARGET_ID,
                highlightTargetId = highlightTargetId,
                highlightPulse = highlightPulse,
                onHighlightFinished = onHighlightFinished
            )
            .settingsItemClickable(enabled = enabled, onClick = { showDialog = true }),
        leadingContent = {
            Icon(
                imageVector = Icons.Outlined.GraphicEq,
                contentDescription = title,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.onSurface
            )
        },
        headlineContent = { Text(title) },
        supportingContent = {
            Text(stringResource(CoreCommonR.string.settings_playback_loudness_source_offsets_desc))
        },
        trailingContent = {
            Text(
                if (adjustedCount == 0) {
                    stringResource(CoreCommonR.string.settings_playback_loudness_source_offsets_none)
                } else {
                    stringResource(
                        CoreCommonR.string.settings_playback_loudness_source_offsets_adjusted,
                        adjustedCount
                    )
                }
            )
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )

    if (!showDialog || !enabled) return

    MiuixSettingsDialog(
        onDismissRequest = { showDialog = false },
        title = { Text(title) },
        text = {
            ScrollableDialogColumn {
                rows.forEach { row ->
                    SourceOffsetSlider(
                        title = stringResource(row.titleRes),
                        valueDb = row.value,
                        onValueChangeFinished = { db -> scope.launch { row.update(db) } }
                    )
                }
            }
        },
        dismissButton = {
            MiuixSettingsTextButton(
                enabled = adjustedCount > 0,
                onClick = { scope.launch { rows.forEach { it.update(default) } } },
                text = { Text(stringResource(CoreCommonR.string.action_reset)) }
            )
        },
        confirmButton = {
            MiuixSettingsTextButton(
                onClick = { showDialog = false },
                text = { Text(stringResource(CoreCommonR.string.action_close)) }
            )
        }
    )
}

@Composable
private fun SourceOffsetSlider(
    title: String,
    valueDb: Int,
    onValueChangeFinished: (Int) -> Unit
) {
    var pending by remember { mutableFloatStateOf(valueDb.toFloat()) }
    LaunchedEffect(valueDb) { pending = valueDb.toFloat() }
    val pendingDb = normalizePlaybackLoudnessSourceOffsetDb(pending.roundToInt())

    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = formatLoudnessDb(pendingDb),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        MiuixSettingsSlider(
            value = pending,
            onValueChange = { pending = it },
            onValueChangeFinished = { onValueChangeFinished(pendingDb) },
            valueRange = MIN_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB.toFloat()..
                MAX_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB.toFloat(),
            steps = MAX_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB - MIN_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB - 1
        )
    }
}

internal fun formatLoudnessDb(db: Int): String = if (db > 0) "+$db dB" else "$db dB"
