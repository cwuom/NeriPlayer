package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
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
import moe.ouom.neriplayer.ui.screen.calibration.LocalOpenHeadFit
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingChevron
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingIcon
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingPageLinkRow
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.component.settingsItemClickable
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

internal data class SpatialAudioUse(
    val enabled: Boolean,
    /** 接着的耳机现在放得出来 */
    val playable: Boolean,
    val remixesChannels: Boolean,
    val rendersInApp: Boolean = false,
    /** 正在放的这首铺得开，单声道的不行 */
    val fits: Boolean = true
) {
    /** 正在铺开，音效里的“空间”分区让给它 */
    val active: Boolean get() = enabled && playable && fits && !remixesChannels
}

@Composable
internal fun rememberSpatialAudioUse(): SpatialAudioUse {
    if (!remember { SpatialAudio.supported() }) return SpatialAudioUse(enabled = false, playable = false, remixesChannels = false)
    val playback = AutoSettingsSchema.playback
    val repository = rememberAutoSettingSpecRepository()
    val enabled by remember(repository) { repository.flow(playback.spatialAudioEnabled) }.collectAsState(playback.spatialAudioEnabled.defaultValue)
    val inApp by remember(repository) { repository.flow(playback.spatialAppRenderEnabled) }.collectAsState(playback.spatialAppRenderEnabled.defaultValue)
    val playable by remember(inApp) { if (inApp) SpatialAudio.onHeadphones else SpatialAudio.playable }.collectAsState(true)
    val fits by SpatialAudio.fits.collectAsStateWithLifecycle()
    val settings by PlayerManager.audioEffectsSettingsFlow.collectAsStateWithLifecycle()
    val output by PlayerManager.audioEffectsOutputFlow.collectAsStateWithLifecycle()
    val profile = settings.profileFor(output.route, output.deviceKey)
    return SpatialAudioUse(enabled, playable, remixesChannels = profile.enabled && profile.sound.remixesChannels, rendersInApp = inApp, fits = fits)
}

/** 空间音频的开关 */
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
    MiuixSettingsSectionCard {
        SpatialAudioSettings()
        SettingPageLinkRow(SettingsPage.SpatialAudio)
    }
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
            !use.playable && use.rendersInApp -> Text(stringResource(CoreCommonR.string.spatial_needs_headphones))
            !use.playable -> Text(stringResource(CoreCommonR.string.settings_spatial_audio_unavailable))
            use.remixesChannels -> Text(stringResource(CoreCommonR.string.settings_spatial_audio_remixed))
        }
    }
}

/** 由应用渲染；和系统、耳机自带的空间音频二选一 */
@Composable
internal fun SpatialAppRenderSetting() {
    if (!remember { SpatialAudio.supported() }) return
    val setting = AutoSettingsSchema.playback.spatialAppRenderEnabled
    val repository = rememberAutoSettingSpecRepository()
    val enabled by remember(repository) { repository.flow(setting) }.collectAsState(setting.defaultValue)
    val scope = rememberStorageSafeScope()
    val change: (Boolean) -> Unit = { scope.launch { repository.set(setting, it) } }
    AutoSettingSpecListItem(
        setting = setting,
        trailingContent = { MiuixSettingsSwitch(checked = enabled, onCheckedChange = change) },
        onClick = { change(!enabled) }
    )
}

/** 方位校准的入口。头的大小只在由应用渲染时有用，别的时候不出现 */
@Composable
internal fun HeadFitSetting() {
    val open = LocalOpenHeadFit.current ?: return
    if (rememberSpatialAudioUse().rendersInApp) HeadFitRow(open)
}

@Composable
internal fun HeadFitRow(onClick: () -> Unit) {
    val title = stringResource(CoreCommonR.string.head_fit)
    ListItem(
        modifier = Modifier.settingsHighlightTarget("manual:head_fit").settingsItemClickable(onClick = onClick),
        leadingContent = { SettingIcon(null, rememberVectorPainter(Icons.Rounded.Hearing), title) },
        headlineContent = { Text(title) },
        supportingContent = { Text(stringResource(CoreCommonR.string.head_fit_desc)) },
        trailingContent = { SettingChevron() },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}
