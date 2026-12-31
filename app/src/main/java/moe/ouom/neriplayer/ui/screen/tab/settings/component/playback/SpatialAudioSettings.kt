package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.spatial.SpatialAudio
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 空间音频的开关；手机没有系统空间音频时不显示 */
@Composable
internal fun SpatialAudioSettings() {
    if (!remember { SpatialAudio.supported() }) return
    val setting = AutoSettingsSchema.playback.spatialAudioEnabled
    val repository = rememberAutoSettingSpecRepository()
    val enabled by remember(repository) { repository.flow(setting) }.collectAsState(setting.defaultValue)
    val playable by SpatialAudio.playable.collectAsState(true)
    val scope = rememberStorageSafeScope()
    SpatialAudioRow(enabled, playable) { scope.launch { repository.set(setting, it) } }
}

/** 音效页里单独成一张卡片，不跟着音效的总开关变灰 */
@Composable
internal fun SpatialAudioCard() {
    if (!remember { SpatialAudio.supported() }) return
    MiuixSettingsSectionCard { SpatialAudioSettings() }
}

@Composable
internal fun SpatialAudioRow(enabled: Boolean, playable: Boolean, onChange: (Boolean) -> Unit) {
    AutoSettingSpecListItem(
        setting = AutoSettingsSchema.playback.spatialAudioEnabled,
        supportingContent = { SpatialAudioStatus(unavailable = enabled && !playable) },
        trailingContent = { MiuixSettingsSwitch(checked = enabled, onCheckedChange = onChange) },
        onClick = { onChange(!enabled) }
    )
}

@Composable
internal fun SpatialAudioStatus(unavailable: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(CoreCommonR.string.settings_spatial_audio_desc))
        if (unavailable) Text(stringResource(CoreCommonR.string.settings_spatial_audio_unavailable))
    }
}
