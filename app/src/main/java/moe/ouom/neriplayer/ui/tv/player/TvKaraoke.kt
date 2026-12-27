package moe.ouom.neriplayer.ui.tv.player

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.karaoke.Karaoke
import moe.ouom.neriplayer.core.player.karaoke.KaraokeController
import moe.ouom.neriplayer.data.model.playback.karaoke.KARAOKE_LEVEL_UNITY
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeMixPreset
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeUiState
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.screen.nowplaying.karaoke.formatKaraokeLevel
import moe.ouom.neriplayer.ui.screen.nowplaying.karaoke.karaokeInstallFailureText
import moe.ouom.neriplayer.ui.screen.nowplaying.karaoke.karaokePresetLabel
import moe.ouom.neriplayer.ui.screen.nowplaying.karaoke.karaokeProgressText
import moe.ouom.neriplayer.ui.screen.nowplaying.karaoke.karaokeSetupText
import moe.ouom.neriplayer.ui.screen.nowplaying.karaoke.karaokeStatusText

/** 卡拉 OK：开关、三种现成的配比和下载模型；逐项微调留给手机 */
@Composable
internal fun TvKaraokeRow(panels: BigPanelState) {
    val controller = remember { Karaoke.controllerOrNull() } ?: return
    val state by controller.state.collectAsStateWithLifecycle()
    val title = stringResource(CoreCommonR.string.karaoke_title)
    BigOptionRow(
        title = title,
        value = if (state.enabled) tvKaraokeMix(state) else null,
        icon = Icons.Rounded.Mic,
        onClick = { panels.show(title) { TvKaraokePanel(controller) } }
    )
}

/** 现在是哪种配比；手机上单独调过响度的，写出两个数 */
@Composable
private fun tvKaraokeMix(state: KaraokeUiState): String {
    val preset = KaraokeMixPreset.entries.firstOrNull { it.matches(state.settings) }
    return when {
        preset != null -> stringResource(karaokePresetLabel(preset))
        state.settings.isOriginalMix -> stringResource(CoreCommonR.string.karaoke_preset_original)
        else -> "${formatKaraokeLevel(state.settings.vocalLevel)} / ${formatKaraokeLevel(state.settings.accompanimentLevel)}"
    }
}

@Composable
internal fun TvKaraokePanel(controller: KaraokeController) {
    val state by controller.state.collectAsStateWithLifecycle()
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // 开着的时候模型出了问题，也要能关掉
        if (state.ready || state.enabled) TvKaraokeSwitch(state, controller)
        if (state.ready) TvKaraokeMixes(state, controller) else TvKaraokeSetup(state, controller)
    }
}

@Composable
private fun TvKaraokeSwitch(state: KaraokeUiState, controller: KaraokeController) = BigOptionRow(
    title = stringResource(CoreCommonR.string.karaoke_title),
    summary = stringResource(
        karaokeStatusText(state), formatKaraokeLevel(state.settings.vocalLevel), formatKaraokeLevel(state.settings.accompanimentLevel)
    ),
    switched = state.enabled,
    onClick = { controller.setEnabled(!state.enabled) }
)

@Composable
private fun TvKaraokeMixes(state: KaraokeUiState, controller: KaraokeController) {
    KaraokeMixPreset.entries.forEach { preset ->
        BigOptionRow(
            title = stringResource(karaokePresetLabel(preset)),
            checked = state.enabled && preset.matches(state.settings),
            onClick = {
                controller.updateSettings(preset::applyTo)
                controller.setEnabled(true)
            }
        )
    }
    BigOptionRow(
        title = stringResource(CoreCommonR.string.karaoke_preset_original),
        checked = state.enabled && state.settings.isOriginalMix,
        onClick = { controller.updateSettings { it.copy(vocalLevel = KARAOKE_LEVEL_UNITY, accompanimentLevel = KARAOKE_LEVEL_UNITY) } }
    )
}

@Composable
private fun TvKaraokeSetup(state: KaraokeUiState, controller: KaraokeController) {
    val install = state.install
    val failure = (install as? KaraokeInstallState.Failed)?.let { karaokeInstallFailureText(it.reason) }
    Text(
        stringResource(failure ?: karaokeSetupText(state)),
        style = BigText.body, color = LocalContentColor.current.copy(alpha = 0.8f), modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
    )
    if (state.advice?.supported == false) return
    if (install is KaraokeInstallState.Downloading) return BigOptionRow(
        title = stringResource(CoreCommonR.string.karaoke_download_cancel),
        summary = karaokeProgressText(install),
        icon = Icons.Rounded.Close,
        onClick = controller::cancelInstall
    )
    val size = state.pendingDownloadBytes
    BigOptionRow(
        title = when {
            failure != null -> stringResource(CoreCommonR.string.karaoke_download_retry)
            size > 0 -> stringResource(CoreCommonR.string.karaoke_download_size, Formatter.formatShortFileSize(LocalContext.current, size))
            else -> stringResource(CoreCommonR.string.karaoke_download)
        },
        icon = Icons.Rounded.Download,
        enabled = !install.busy,
        onClick = { controller.install(thenEnable = true) }
    )
}
