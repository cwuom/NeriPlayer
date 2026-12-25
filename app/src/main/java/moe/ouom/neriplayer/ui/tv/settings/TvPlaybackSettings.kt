package moe.ouom.neriplayer.ui.tv.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsBuiltInPresets
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsOutput
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsPresetIds
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSettings
import moe.ouom.neriplayer.data.model.playback.effects.applyBuiltInPreset
import moe.ouom.neriplayer.data.model.playback.effects.applyUserPreset
import moe.ouom.neriplayer.data.model.playback.effects.findAudioEffectsBuiltInPreset
import moe.ouom.neriplayer.data.model.playback.effects.profileFor
import moe.ouom.neriplayer.data.model.playback.effects.updateProfileFor
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.audioEffectsPresetNameRes
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.AudioQualityPlatform
import moe.ouom.neriplayer.ui.tv.shell.LocalTv

private val Speeds = listOf(0.5f, 0.75f, 0.9f, 1f, 1.1f, 1.25f, 1.5f, 2f)
private const val PresetOff = ""

@Composable
internal fun TvPlaybackRows() {
    val repo = AppContainer.settingsRepo
    val playback = AutoSettingsSchema.playback
    TvPresetRow()
    TvSpeedRow()
    TvOutputRows()
    TvEntrySwitch(playback.playbackFadeIn, repo.playbackFadeInFlow, repo::setPlaybackFadeIn)
    TvEntrySwitch(playback.playbackCrossfadeNext, repo.playbackCrossfadeNextFlow, repo::setPlaybackCrossfadeNext)
    TvEntrySwitch(playback.keepLastPlaybackProgress, repo.keepLastPlaybackProgressFlow, repo::setKeepLastPlaybackProgress)
    TvEntrySwitch(playback.rememberLongFormPlaybackProgress, repo.rememberLongFormPlaybackProgressFlow, repo::setRememberLongFormPlaybackProgress)
    TvEntrySwitch(playback.keepPlaybackModeState, repo.keepPlaybackModeStateFlow, repo::setKeepPlaybackModeState)
    TvEntrySwitch(playback.neteaseAutoSourceSwitch, repo.neteaseAutoSourceSwitchFlow, repo::setNeteaseAutoSourceSwitch)
    TvEntrySwitch(playback.neteaseLocalSourceFallback, repo.neteaseLocalSourceFallbackFlow, repo::setNeteaseLocalSourceFallback)
    TvSpecSwitch(playback.biliSponsorBlockEnabled)
    TvEntrySwitch(playback.stopOnBluetoothDisconnect, repo.stopOnBluetoothDisconnectFlow, repo::setStopOnBluetoothDisconnect)
    TvEntrySwitch(playback.allowMixedPlayback, repo.allowMixedPlaybackFlow, repo::setAllowMixedPlayback)
    TvEntrySwitch(playback.preemptAudioFocus, repo.preemptAudioFocusFlow, repo::setPreemptAudioFocus)
    TvEntrySwitch(playback.sleepTimerFinishCurrentOnExpiry, repo.sleepTimerFinishCurrentOnExpiryFlow, repo::setSleepTimerFinishCurrentOnExpiry)
}

/** 会改变声音怎么输出的几项，改完要立刻通知播放器 */
@Composable
private fun TvOutputRows() {
    val tv = LocalTv.current
    val repo = AppContainer.settingsRepo
    val playback = AutoSettingsSchema.playback
    TvEntrySwitch(playback.playbackVolumeNormalizationEnabled, repo.playbackVolumeNormalizationEnabledFlow) {
        PlayerManager.setPlaybackVolumeNormalizationEnabled(it)
    }
    TvEntrySwitch(playback.playbackHighResolutionOutputEnabled, repo.playbackHighResolutionOutputEnabledFlow) {
        PlayerManager.setPlaybackHighResolutionOutputEnabled(it)
        tv.tell(tv.context.getString(CoreCommonR.string.settings_restart_hint))
    }
    TvEntrySwitch(playback.usbExclusivePlayback, repo.usbExclusivePlaybackFlow) {
        if (PlayerManager.beginUsbExclusiveToggleTransitionFromUi(it)) repo.setUsbExclusivePlayback(it)
    }
}

/** 音效只给现成的预设，细调均衡器要在手机上做 */
@Composable
private fun TvPresetRow() {
    val settings by PlayerManager.audioEffectsSettingsFlow.collectAsStateWithLifecycle()
    val output by PlayerManager.audioEffectsOutputFlow.collectAsStateWithLifecycle()
    val profile = settings.profileFor(output.route, output.deviceKey)
    val custom = stringResource(AppR.string.audio_effects_preset_custom)
    val options = listOf(TvChoice(PresetOff, stringResource(AppR.string.audio_effects_off))) +
        settings.userPresets.map { TvChoice(it.id, it.name) } +
        AudioEffectsBuiltInPresets.map { preset -> TvChoice(preset.id, audioEffectsPresetNameRes(preset.id)?.let { stringResource(it) } ?: preset.id) }
    val current = if (profile.enabled) profile.presetId else PresetOff
    TvChoiceRow(
        title = stringResource(AppR.string.audio_effects_presets_title),
        options = options,
        current = current,
        focusKey = "sound_preset",
        value = options.firstOrNull { it.value == current }?.label ?: custom,
        onSelect = { id -> PlayerManager.updateAudioEffects { it.withPreset(id, output) } }
    )
}

internal fun AudioEffectsSettings.withPreset(id: String, output: AudioEffectsOutput): AudioEffectsSettings {
    val builtIn = findAudioEffectsBuiltInPreset(id)
    val saved = userPresets.firstOrNull { it.id == id }
    return updateProfileFor(output.route, output.deviceKey) { profile ->
        when {
            saved != null -> profile.applyUserPreset(saved)
            builtIn == null || id == AudioEffectsPresetIds.CUSTOM -> profile.copy(enabled = false)
            else -> profile.applyBuiltInPreset(builtIn)
        }
    }
}

@Composable
private fun TvSpeedRow() {
    val speed by AppContainer.settingsRepo.playbackSpeedFlow.collectAsStateWithLifecycle(initialValue = 1f)
    TvChoiceRow(
        title = stringResource(AppR.string.audio_effects_speed),
        options = Speeds.map { TvChoice(it, speedLabel(it)) },
        current = Speeds.firstOrNull { abs(it - speed) < 0.005f } ?: speed,
        focusKey = "speed",
        value = speedLabel(speed),
        onSelect = { PlayerManager.setPlaybackSpeed(it) }
    )
}

private fun speedLabel(speed: Float): String = String.format(Locale.ROOT, "%.2f", speed).trimEnd('0').trimEnd('.') + "×"

@Composable
internal fun TvQualityRows() {
    val repo = AppContainer.settingsRepo
    val youTubeEnabled by repo.youtubeEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    val sameOnMobile by repo.mobileDataFollowDefaultAudioQualityFlow.collectAsStateWithLifecycle(initialValue = true)
    TvQualityRow(AppR.string.platform_netease, AudioQualityPlatform.Netease, repo.audioQualityFlow, repo::setAudioQuality)
    TvQualityRow(AppR.string.platform_bilibili, AudioQualityPlatform.Bilibili, repo.biliAudioQualityFlow, repo::setBiliAudioQuality)
    if (youTubeEnabled) TvQualityRow(
        CoreCommonR.string.library_tab_youtube_music, AudioQualityPlatform.YouTube, repo.youtubeAudioQualityFlow, repo::setYouTubeAudioQuality
    )
    TvEntrySwitch(
        AutoSettingsSchema.audioQuality.mobileDataFollowDefaultAudioQuality,
        repo.mobileDataFollowDefaultAudioQualityFlow, repo::setMobileDataFollowDefaultAudioQuality
    )
    if (sameOnMobile) return
    TvQualityRow(
        CoreCommonR.string.settings_mobile_data_netease_audio_quality, AudioQualityPlatform.Netease,
        repo.mobileDataNeteaseAudioQualityFlow, repo::setMobileDataNeteaseAudioQuality
    )
    TvQualityRow(
        CoreCommonR.string.settings_mobile_data_bili_audio_quality, AudioQualityPlatform.Bilibili,
        repo.mobileDataBiliAudioQualityFlow, repo::setMobileDataBiliAudioQuality
    )
    if (youTubeEnabled) TvQualityRow(
        CoreCommonR.string.settings_mobile_data_youtube_audio_quality, AudioQualityPlatform.YouTube,
        repo.mobileDataYouTubeAudioQualityFlow, repo::setMobileDataYouTubeAudioQuality
    )
}

@Composable
private fun TvQualityRow(@StringRes titleRes: Int, platform: AudioQualityPlatform, stored: Flow<String>, save: suspend (String) -> Unit) {
    val tv = LocalTv.current
    val selected by stored.collectAsStateWithLifecycle(initialValue = "")
    TvChoiceRow(
        title = stringResource(titleRes),
        options = platform.options.map { (key, label) -> TvChoice(key, stringResource(label)) },
        current = selected,
        focusKey = "quality/$titleRes",
        onSelect = { quality ->
            tv.scope.launch { save(quality) }
            platform.noticeFor(quality)?.let { tv.tell(tv.context.getString(it)) }
        }
    )
}
