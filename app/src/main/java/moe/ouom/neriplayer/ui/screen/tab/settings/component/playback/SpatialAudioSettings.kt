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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.spatial.SpatialAudio
import moe.ouom.neriplayer.data.model.playback.effects.profileFor
import moe.ouom.neriplayer.data.model.playback.effects.remixesChannels
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

internal data class SpatialAudioUse(val enabled: Boolean, val playable: Boolean, val remixesChannels: Boolean) {
    /** 播放预处理过的歌时会铺开，音效里的“空间”分区让给它 */
    val active: Boolean get() = enabled && playable && !remixesChannels
}

@Composable
internal fun rememberSpatialAudioUse(): SpatialAudioUse {
    if (!remember { SpatialAudio.supported() }) return SpatialAudioUse(enabled = false, playable = false, remixesChannels = false)
    val setting = AutoSettingsSchema.playback.spatialAudioEnabled
    val repository = rememberAutoSettingSpecRepository()
    val enabled by remember(repository) { repository.flow(setting) }.collectAsState(setting.defaultValue)
    val playable by SpatialAudio.playable.collectAsState(true)
    val settings by PlayerManager.audioEffectsSettingsFlow.collectAsStateWithLifecycle()
    val output by PlayerManager.audioEffectsOutputFlow.collectAsStateWithLifecycle()
    val profile = settings.profileFor(output.route, output.deviceKey)
    return SpatialAudioUse(enabled, playable, remixesChannels = profile.enabled && profile.sound.remixesChannels)
}

/** 空间音频的开关；手机没有系统空间音频时不显示 */
@Composable
internal fun SpatialAudioSettings() {
    if (!remember { SpatialAudio.supported() }) return
    val repository = rememberAutoSettingSpecRepository()
    val scope = rememberStorageSafeScope()
    SpatialAudioRow(rememberSpatialAudioUse()) {
        scope.launch { repository.set(AutoSettingsSchema.playback.spatialAudioEnabled, it) }
    }
}

/** 音效页里单独成一张卡片，不跟着音效的总开关变灰 */
@Composable
internal fun SpatialAudioCard() {
    if (!remember { SpatialAudio.supported() }) return
    MiuixSettingsSectionCard { SpatialAudioSettings() }
}

@Composable
internal fun SpatialAudioRow(use: SpatialAudioUse, onChange: (Boolean) -> Unit) {
    AutoSettingSpecListItem(
        setting = AutoSettingsSchema.playback.spatialAudioEnabled,
        supportingContent = { SpatialAudioStatus(use) },
        trailingContent = { MiuixSettingsSwitch(checked = use.enabled, onCheckedChange = onChange) },
        onClick = { onChange(!use.enabled) }
    )
}

@Composable
internal fun SpatialAudioStatus(use: SpatialAudioUse) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(CoreCommonR.string.settings_spatial_audio_desc))
        when {
            !use.enabled -> Unit
            !use.playable -> Text(stringResource(CoreCommonR.string.settings_spatial_audio_unavailable))
            use.remixesChannels -> Text(stringResource(CoreCommonR.string.settings_spatial_audio_remixed))
        }
    }
}
