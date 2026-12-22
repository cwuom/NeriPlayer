package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Icon
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import moe.ouom.neriplayer.ui.component.control.RadioButton
import androidx.compose.material3.Text
import moe.ouom.neriplayer.ui.component.control.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.format.formatFileSize
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeCompute
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelInfo
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeUiState
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.common.R as CoreCommonR

internal class KaraokeModelActions(
    val onDownload: () -> Unit,
    val onCancel: () -> Unit,
    val onImport: () -> Unit,
    val onSelect: (String) -> Unit,
    val onDelete: (String) -> Unit
)

/** 还没有可用模型时显示，代替混音区 */
@Composable
internal fun KaraokeSetupCard(
    state: KaraokeUiState,
    actions: KaraokeModelActions,
    onSelectCompute: (KaraokeCompute) -> Unit,
    onRetryNpu: () -> Unit
) {
    val supported = state.advice?.supported != false
    KaraokeCard {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(CoreCommonR.string.karaoke_setup_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = stringResource(karaokeSetupText(state)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (supported) {
                if (state.models.size > 1) KaraokeModelRows(state, actions, allowDelete = false)
                if (karaokeSetupOffersCompute(state)) KaraokeComputePicker(state.settings.compute, onSelectCompute)
                KaraokeInstallControls(state, actions)
                if (karaokeSetupOffersNpuRetry(state) && !state.install.busy) {
                    TextButton(onClick = onRetryNpu) { Text(stringResource(CoreCommonR.string.karaoke_compute_npu_retry)) }
                }
            }
        }
    }
}

@Composable
internal fun KaraokeModelsCard(state: KaraokeUiState, actions: KaraokeModelActions) {
    KaraokeCard {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(CoreCommonR.string.karaoke_models),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                // 下载 NPU 版时导入会被忽略，不给入口
                if (state.install == KaraokeInstallState.Installed && !state.npu.install.busy) {
                    TextButton(onClick = actions.onImport) { Text(stringResource(CoreCommonR.string.karaoke_import)) }
                }
            }
            KaraokeModelRows(state, actions, allowDelete = true)
            state.fallback?.let { fallback ->
                Text(
                    text = stringResource(karaokeFallbackText(fallback)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("karaokeFallback")
                )
            }
            AnimatedVisibility(visible = state.install != KaraokeInstallState.Installed) {
                KaraokeInstallControls(state, actions)
            }
        }
    }
}

@Composable
private fun KaraokeModelRows(state: KaraokeUiState, actions: KaraokeModelActions, allowDelete: Boolean) {
    val busy = state.install.busy || state.npu.install.busy
    Column {
        state.models.forEach { model ->
            KaraokeModelRow(
                model = model,
                selected = model.id == state.selectedModelId,
                recommended = model.tier == state.advice?.recommendedTier,
                enabled = !busy,
                onSelect = { actions.onSelect(model.id) },
                onDelete = if (allowDelete && model.installed && !busy) ({ actions.onDelete(model.id) }) else null
            )
        }
    }
}

@Composable
private fun KaraokeModelRow(
    model: KaraokeModelInfo,
    selected: Boolean,
    recommended: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    onDelete: (() -> Unit)?
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(karaokeTierLabel(model.tier)), style = MaterialTheme.typography.bodyLarge)
                if (recommended) {
                    Text(
                        text = stringResource(CoreCommonR.string.karaoke_model_recommended),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Text(
                text = stringResource(karaokeTierDescription(model.tier)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            KaraokeModelFootprint(model)
        }
        if (onDelete != null) {
            HapticIconButton(onClick = onDelete) {
                Icon(
                    Icons.Outlined.DeleteOutline,
                    contentDescription = stringResource(CoreCommonR.string.karaoke_model_delete),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** 下载大小和运行时占用的内存，让用户在下载之前就知道代价 */
@Composable
private fun KaraokeModelFootprint(model: KaraokeModelInfo) {
    val size = formatFileSize(model.sizeBytes)
    val download = if (model.installed) stringResource(CoreCommonR.string.karaoke_model_installed, size) else size
    Text(
        text = if (model.memoryMb > 0) {
            download + " · " + stringResource(CoreCommonR.string.karaoke_model_memory, model.memoryMb)
        } else {
            download
        },
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    if (!model.fitsMemory) {
        Text(
            text = stringResource(CoreCommonR.string.karaoke_model_memory_tight),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.error
        )
    }
}

@Composable
private fun KaraokeInstallControls(state: KaraokeUiState, actions: KaraokeModelActions) {
    val install = state.install
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (install is KaraokeInstallState.Downloading) {
            KaraokeDownloadProgress(install, actions.onCancel)
            return@Column
        }
        if (install == KaraokeInstallState.Importing) {
            KaraokeImportProgress()
            return@Column
        }
        if (install is KaraokeInstallState.Failed) {
            Text(
                text = stringResource(karaokeInstallFailureText(install.reason)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            MiuixSettingsButton(onClick = actions.onDownload, modifier = Modifier.weight(1f)) {
                Text(
                    when {
                        karaokeCanRetryDownload(install) -> stringResource(CoreCommonR.string.karaoke_download_retry)
                        state.pendingDownloadBytes > 0L -> stringResource(
                            CoreCommonR.string.karaoke_download_size, formatFileSize(state.pendingDownloadBytes)
                        )
                        else -> stringResource(CoreCommonR.string.karaoke_download)
                    }
                )
            }
            TextButton(onClick = actions.onImport) { Text(stringResource(CoreCommonR.string.karaoke_import)) }
        }
    }
}

@Composable
private fun KaraokeImportProgress() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LinearProgressIndicator(modifier = Modifier.karaokeProgressBar())
        Text(
            text = stringResource(CoreCommonR.string.karaoke_importing),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun Modifier.karaokeProgressBar(): Modifier = fillMaxWidth().height(8.dp).clip(CircleShape)

@Composable
internal fun KaraokeDownloadProgress(progress: KaraokeInstallState.Downloading, onCancel: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (progress.totalBytes > 0L) {
            LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.karaokeProgressBar())
        } else {
            LinearProgressIndicator(modifier = Modifier.karaokeProgressBar())
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = karaokeProgressText(progress),
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onCancel) { Text(stringResource(CoreCommonR.string.karaoke_download_cancel)) }
        }
    }
}

@Composable
private fun karaokeProgressText(progress: KaraokeInstallState.Downloading): String {
    if (progress.totalBytes <= 0L) return stringResource(CoreCommonR.string.karaoke_downloading_connecting)
    val text = when (progress.stage) {
        KaraokeDownloadStage.RUNTIME -> CoreCommonR.string.karaoke_downloading_runtime
        KaraokeDownloadStage.MODEL -> CoreCommonR.string.karaoke_downloading_model
    }
    return stringResource(text, formatFileSize(progress.downloadedBytes), formatFileSize(progress.totalBytes))
}
