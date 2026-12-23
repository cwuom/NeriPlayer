package moe.ouom.neriplayer.ui.screen.tab.settings.component.download

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.download.network.MAX_DOWNLOAD_PARALLELISM
import moe.ouom.neriplayer.core.player.download.network.normalizeDownloadParallelism
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecSwitchItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingChevron
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.component.settingsItemClickable
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSlider
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.ui.util.saveSafely

/** The download manager and how downloads are processed on the way in. */
@Composable
internal fun SettingsDownloadTasksContent(onNavigateToDownloadManager: () -> Unit) {
    DownloadManagerRow(onNavigateToDownloadManager)
    AutoDownloadFavoritesSetting()
    AutoSettingSpecSwitchItem(setting = AutoSettingsSchema.download.downloadMetadataPostProcessingEnabled)
    AutoSettingSpecSwitchItem(setting = AutoSettingsSchema.download.standardizedLyricEmbeddingEnabled)
    DownloadParallelismSettingItem()
}

@Composable
private fun DownloadManagerRow(onNavigateToDownloadManager: () -> Unit) {
    val batchDownloadProgress by GlobalDownloadManager.batchDownloadProgressFlow.collectAsState()
    val taskSummary by GlobalDownloadManager.downloadTaskSummary.collectAsState()
    val visibleProgress = batchDownloadProgress?.takeIf { taskSummary.hasPendingTasks }

    if (
        visibleProgress != null ||
        taskSummary.hasPendingTasks ||
        taskSummary.hasFailedTasks
    ) {
        ListItem(
            leadingContent = {
                Icon(
                    Icons.Outlined.Download,
                    contentDescription = stringResource(CoreCommonR.string.settings_download_progress),
                    tint = if (taskSummary.hasPendingTasks) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                )
            },
            headlineContent = {
                Text(
                    stringResource(
                        if (taskSummary.hasPendingTasks) {
                            CoreCommonR.string.download_progress
                        } else {
                            CoreCommonR.string.download_failed
                        }
                    )
                )
            },
            supportingContent = {
                when {
                    visibleProgress != null -> {
                        Text(
                            stringResource(
                                CoreCommonR.string.settings_download_songs_count,
                                visibleProgress.completedSongs,
                                visibleProgress.totalSongs
                            )
                        )
                    }

                    taskSummary.hasPendingTasks -> {
                        Text(
                            pluralStringResource(
                                AppR.plurals.download_tasks_count,
                                taskSummary.pendingTaskCount,
                                taskSummary.pendingTaskCount
                            )
                        )
                    }

                    else -> {
                        Text(
                            pluralStringResource(
                                AppR.plurals.download_failed_songs_count,
                                taskSummary.failedTaskCount,
                                taskSummary.failedTaskCount
                            )
                        )
                    }
                }
            },
            trailingContent = {
                if (taskSummary.hasPendingTasks) {
                    MiuixSettingsTextButton(
                        onClick = { GlobalDownloadManager.cancelAllDownloadTasks() },
                        enabled = taskSummary.hasPendingTasks
                    ) {
                        Text(
                            stringResource(CoreCommonR.string.action_cancel),
                            color = if (taskSummary.hasPendingTasks) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            },
            modifier = Modifier.settingsItemClickable(onClick = onNavigateToDownloadManager),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent)
        )

        if (visibleProgress != null) {
            LinearProgressIndicator(
                progress = { (visibleProgress.percentage / 100f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp)
            )
        }

    } else {
        ListItem(
            leadingContent = {
                Icon(
                    Icons.Outlined.Download,
                    contentDescription = stringResource(CoreCommonR.string.settings_download_manager),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            headlineContent = { Text(stringResource(CoreCommonR.string.download_title)) },
            supportingContent = { Text(stringResource(CoreCommonR.string.download_desc)) },
            trailingContent = { SettingChevron() },
            modifier = Modifier.settingsItemClickable(onClick = onNavigateToDownloadManager),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent)
        )
    }
}

@Composable
private fun DownloadParallelismSettingItem() {
    val setting = AutoSettingsSchema.download.downloadParallelism
    val repository = rememberAutoSettingSpecRepository()
    val scope = rememberStorageSafeScope()
    val flow = remember(repository, setting) { repository.flow(setting) }
    val savedValue by flow.collectAsState(initial = setting.defaultValue)
    val normalizedValue = normalizeDownloadParallelism(savedValue)
    var sliderValue by remember { mutableFloatStateOf(normalizedValue.toFloat()) }
    var edits by remember { mutableIntStateOf(0) }

    LaunchedEffect(normalizedValue) {
        if (sliderValue.roundToInt() != normalizedValue) {
            sliderValue = normalizedValue.toFloat()
        }
    }

    AutoSettingSpecListItem(
        setting = setting,
        supportingContent = {
            val displayValue = normalizeDownloadParallelism(sliderValue.roundToInt())
            Column {
                Text(
                    text = stringResource(
                        CoreCommonR.string.settings_download_parallelism_current,
                        displayValue,
                        MAX_DOWNLOAD_PARALLELISM
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                MiuixSettingsSlider(
                    value = sliderValue,
                    onValueChange = { value ->
                        edits++
                        sliderValue = normalizeDownloadParallelism(value.roundToInt()).toFloat()
                    },
                    onValueChangeFinished = {
                        val nextValue = normalizeDownloadParallelism(sliderValue.roundToInt())
                        sliderValue = nextValue.toFloat()
                        val edit = edits
                        scope.launch {
                            val saved = saveSafely { repository.setDownloadParallelism(nextValue) }
                            // 期间又拖过的话，以新的为准
                            if (!saved && edits == edit) sliderValue = normalizedValue.toFloat()
                        }
                    },
                    valueRange = 1f..MAX_DOWNLOAD_PARALLELISM.toFloat(),
                    steps = MAX_DOWNLOAD_PARALLELISM - 2
                )
            }
        }
    )
}
