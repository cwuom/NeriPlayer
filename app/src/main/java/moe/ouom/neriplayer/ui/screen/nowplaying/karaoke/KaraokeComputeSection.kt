package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import moe.ouom.neriplayer.ui.component.control.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.format.formatFileSize
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeCompute
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeUiState
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.common.R as CoreCommonR

internal class KaraokeNpuActions(val onDownload: () -> Unit, val onCancel: () -> Unit, val onRetry: () -> Unit)

/** 选择用哪个处理器计算；芯片没有可用的 NPU 运行库时不显示 */
@Composable
internal fun KaraokeComputeSection(state: KaraokeUiState, onSelect: (KaraokeCompute) -> Unit, actions: KaraokeNpuActions) {
    if (!state.npu.supported) return
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp).testTag("karaokeCompute"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        KaraokeComputePicker(state.settings.compute, karaokeComputeNote(state), onSelect, warning = karaokeNpuIssueShown(state))
        val install = state.npu.install
        when {
            install is KaraokeInstallState.Downloading -> KaraokeDownloadProgress(install, actions.onCancel)
            karaokeNpuIssueShown(state) -> TextButton(onClick = actions.onRetry) {
                Text(stringResource(CoreCommonR.string.karaoke_compute_npu_retry))
            }
            karaokeOffersNpuDownload(state) -> KaraokeNpuDownload(state, actions.onDownload)
        }
        KaraokeProxyOffer(
            offered = install.cannotReachGitHub && karaokeOffersNpuDownload(state),
            // 看说明的时候可能已经在后台装好，或者改用处理器计算，不再需要这些文件
            onEnabled = { if (karaokeOffersNpuDownload(state)) actions.onDownload() }
        )
    }
}

/** [note] 用一句话说清选中的是什么，光看缩写分不清该选哪个 */
@Composable
internal fun KaraokeComputePicker(
    selected: KaraokeCompute,
    @StringRes note: Int,
    onSelect: (KaraokeCompute) -> Unit,
    warning: Boolean = false
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(CoreCommonR.string.karaoke_compute),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        KaraokeSegmentedRow(
            labels = KaraokeCompute.entries.map { stringResource(karaokeComputeLabel(it)) },
            selectedIndex = selected.ordinal,
            container = MaterialTheme.colorScheme.surfaceContainerHighest,
            onSelect = { index -> onSelect(KaraokeCompute.entries[index]) }
        )
        Text(
            text = stringResource(note),
            style = MaterialTheme.typography.bodySmall,
            color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun KaraokeNpuDownload(state: KaraokeUiState, onDownload: () -> Unit) {
    val install = state.npu.install
    if (install is KaraokeInstallState.Failed) {
        Text(
            text = stringResource(karaokeInstallFailureText(install.reason)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    }
    MiuixSettingsButton(
        onClick = onDownload,
        modifier = Modifier.fillMaxWidth(),
        enabled = !state.install.busy
    ) {
        Text(stringResource(CoreCommonR.string.karaoke_compute_npu_download, formatFileSize(state.npu.pendingBytes)))
    }
}
