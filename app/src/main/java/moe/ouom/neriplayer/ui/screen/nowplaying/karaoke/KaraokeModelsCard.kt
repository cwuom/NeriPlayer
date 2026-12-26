package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.format.formatFileSize
import moe.ouom.neriplayer.core.player.karaoke.Karaoke
import moe.ouom.neriplayer.core.player.karaoke.KaraokeController
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeCompute
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelInfo
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeUiState
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import moe.ouom.neriplayer.ui.component.control.RadioButton
import moe.ouom.neriplayer.ui.component.control.TextButton
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.update.GitHubProxyOffer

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
    KaraokeCard {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(CoreCommonR.string.karaoke_setup_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            KaraokeSetupContent(state, actions, onSelectCompute, onRetryNpu)
        }
    }
}

/** 选模型、下载或导入；没有卡片底，播放页面板和设置页共用 */
@Composable
internal fun KaraokeSetupContent(
    state: KaraokeUiState,
    actions: KaraokeModelActions,
    onSelectCompute: (KaraokeCompute) -> Unit,
    onRetryNpu: () -> Unit,
    @StringRes message: Int? = karaokeSetupText(state)
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (message != null) {
            Text(
                text = stringResource(message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (state.advice?.supported == false) return@Column
        if (state.models.size > 1) KaraokeModelRows(state, actions, allowDelete = false)
        if (karaokeSetupOffersCompute(state)) {
            KaraokeComputePicker(state.settings.compute, karaokeComputeDescription(state.settings.compute), onSelectCompute)
        }
        KaraokeInstallControls(state, actions)
        if (karaokeSetupOffersNpuRetry(state) && !state.install.busy) {
            TextButton(onClick = onRetryNpu) { Text(stringResource(CoreCommonR.string.karaoke_compute_npu_retry)) }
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
                KaraokeImportAction(state, actions)
            }
            KaraokeModelsContent(state, actions)
        }
    }
}

/** 下载 NPU 版时导入会被忽略，不给入口 */
@Composable
private fun KaraokeImportAction(state: KaraokeUiState, actions: KaraokeModelActions) {
    if (state.install != KaraokeInstallState.Installed || state.npu.install.busy) return
    TextButton(onClick = actions.onImport) { Text(stringResource(CoreCommonR.string.karaoke_import)) }
}

@Composable
private fun KaraokeModelsContent(state: KaraokeUiState, actions: KaraokeModelActions) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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

/**
 * 在播放页之外管理人声分离的模型。这里只准备模型，不会顺手打开卡拉 OK
 *
 * [refreshesCatalog] 为真时出现在屏幕上就联网看有没有新模型
 */
@Composable
internal fun VocalSeparationModels(refreshesCatalog: Boolean = true) {
    val controller = remember { Karaoke.controllerOrNull() } ?: return
    val state by controller.state.collectAsStateWithLifecycle()
    LaunchedEffect(controller, refreshesCatalog) { if (refreshesCatalog) controller.refreshCatalog() }
    val actions = rememberKaraokeModelActions(controller, thenEnable = { false })
    if (state.ready) {
        KaraokeModelsContent(state, actions)
        KaraokeImportAction(state, actions)
    } else {
        KaraokeSetupContent(
            state = state,
            actions = actions,
            onSelectCompute = { compute -> controller.updateSettings { it.copy(compute = compute) } },
            onRetryNpu = controller::retryNpu,
            // 放这一段的卡片自己说明了用途，这里只提示装不了或失败的情况
            message = karaokeSetupText(state).takeIf { it != CoreCommonR.string.karaoke_setup_description }
        )
    }
}

/** 导入先打开系统的文件选择器；[thenEnable] 决定下载或导入完要不要直接打开卡拉 OK */
@Composable
internal fun rememberKaraokeModelActions(controller: KaraokeController, thenEnable: () -> Boolean): KaraokeModelActions {
    val context = LocalContext.current
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) Karaoke.importFrom(context, uris, thenEnable())
    }
    return KaraokeModelActions(
        onDownload = { controller.install(thenEnable = thenEnable()) },
        onCancel = controller::cancelInstall,
        onImport = { importer.launchOrShowUnavailable(context, AnyFile) },
        onSelect = { id -> controller.updateSettings { it.copy(preferredModelId = id) } },
        onDelete = controller::deleteModel
    )
}

private val AnyFile = arrayOf("*/*")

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
                Text(
                    text = stringResource(karaokeTierLabel(model.tier)),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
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

/** 会下载哪一版、有多大、运行时占多少内存，让用户在下载之前就知道代价 */
@Composable
private fun KaraokeModelFootprint(model: KaraokeModelInfo) {
    val size = formatFileSize(model.sizeBytes)
    val download = when {
        model.installed -> stringResource(CoreCommonR.string.karaoke_model_installed, size)
        model.downloadsNpu -> stringResource(CoreCommonR.string.karaoke_model_npu_build, size)
        else -> stringResource(CoreCommonR.string.karaoke_model_cpu_build, size)
    }
    val facts = if (model.memoryMb > 0) {
        listOf(download, stringResource(CoreCommonR.string.karaoke_model_memory, model.memoryMb))
    } else {
        listOf(download)
    }
    facts.forEach { fact ->
        Text(fact, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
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
        when (install) {
            is KaraokeInstallState.Downloading -> KaraokeDownloadProgress(install, actions.onCancel)
            KaraokeInstallState.Importing -> KaraokeImportProgress()
            else -> KaraokeInstallChoices(state, actions)
        }
        KaraokeProxyOffer(offered = install.cannotReachGitHub, onEnabled = actions.onDownload)
    }
}

@Composable
private fun KaraokeInstallChoices(state: KaraokeUiState, actions: KaraokeModelActions) {
    val install = state.install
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

internal val KaraokeInstallState.cannotReachGitHub: Boolean
    get() = this == KaraokeInstallState.Failed(KaraokeInstallFailure.NETWORK)

/** 连不上 GitHub 时可以改用第三方代理，开启以后接着下载 */
@Composable
internal fun KaraokeProxyOffer(offered: Boolean, onEnabled: () -> Unit) {
    GitHubProxyOffer(onEnabled) { ask ->
        if (ask != null && offered) {
            TextButton(onClick = ask, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(AppR.string.app_update_action_use_proxy))
            }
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
internal fun karaokeProgressText(progress: KaraokeInstallState.Downloading): String {
    if (progress.totalBytes <= 0L) return stringResource(CoreCommonR.string.karaoke_downloading_connecting)
    val text = when (progress.stage) {
        KaraokeDownloadStage.RUNTIME -> CoreCommonR.string.karaoke_downloading_runtime
        KaraokeDownloadStage.MODEL -> CoreCommonR.string.karaoke_downloading_model
    }
    return stringResource(text, formatFileSize(progress.downloadedBytes), formatFileSize(progress.totalBytes))
}
