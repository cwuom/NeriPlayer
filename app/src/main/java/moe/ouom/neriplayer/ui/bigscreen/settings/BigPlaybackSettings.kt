package moe.ouom.neriplayer.ui.bigscreen.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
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
import moe.ouom.neriplayer.data.model.playback.PLAYBACK_LOUDNESS_MAX_BOOST_DB_OPTIONS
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
import moe.ouom.neriplayer.data.settings.playback.PLAYBACK_SERVICE_IDLE_SHUTDOWN_MINUTE_OPTIONS
import moe.ouom.neriplayer.ksp.annotations.AutoSettingEntry
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.audioEffectsPresetNameRes
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.AudioQualityPlatform
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.formatLoudnessDb
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

private val Speeds = listOf(0.5f, 0.75f, 0.9f, 1f, 1.1f, 1.25f, 1.5f, 2f)
private const val PresetOff = ""

@Composable
internal fun BigPlaybackRows() {
    val repo = AppContainer.settingsRepo
    val playback = AutoSettingsSchema.playback
    BigPresetRow()
    BigEqualizerRow()
    BigSpeedRow()
    BigOutputRows()
    BigFadeRows()
    BigEntrySwitch(playback.keepLastPlaybackProgress, repo.keepLastPlaybackProgressFlow, repo::setKeepLastPlaybackProgress)
    BigEntrySwitch(playback.rememberLongFormPlaybackProgress, repo.rememberLongFormPlaybackProgressFlow, repo::setRememberLongFormPlaybackProgress)
    BigEntrySwitch(playback.keepPlaybackModeState, repo.keepPlaybackModeStateFlow, repo::setKeepPlaybackModeState)
    BigEntrySwitch(playback.neteaseAutoSourceSwitch, repo.neteaseAutoSourceSwitchFlow, repo::setNeteaseAutoSourceSwitch)
    BigEntrySwitch(playback.neteaseLocalSourceFallback, repo.neteaseLocalSourceFallbackFlow, repo::setNeteaseLocalSourceFallback)
    BigSpecSwitch(playback.dislikeListInPlaybackEnabled)
    BigSpecSwitch(playback.biliSponsorBlockEnabled)
    BigSpecSwitch(AutoSettingsSchema.general.biliSkipSegmentPromptEnabled)
    BigEntrySwitch(playback.stopOnBluetoothDisconnect, repo.stopOnBluetoothDisconnectFlow, repo::setStopOnBluetoothDisconnect)
    BigEntrySwitch(playback.allowMixedPlayback, repo.allowMixedPlaybackFlow, repo::setAllowMixedPlayback)
    BigEntrySwitch(playback.preemptAudioFocus, repo.preemptAudioFocusFlow, repo::setPreemptAudioFocus)
    BigEntrySwitch(playback.sleepTimerFinishCurrentOnExpiry, repo.sleepTimerFinishCurrentOnExpiryFlow, repo::setSleepTimerFinishCurrentOnExpiry)
    BigSpecChoice(AutoSettingsSchema.general.playbackServiceIdleShutdownMinutes, PLAYBACK_SERVICE_IDLE_SHUTDOWN_MINUTE_OPTIONS.map { minutes ->
        BigChoice(
            minutes, if (minutes == 0) stringResource(CoreCommonR.string.settings_playback_idle_shutdown_off)
            else pluralStringResource(AppR.plurals.settings_playback_idle_shutdown_minutes, minutes, minutes)
        )
    })
}

/** 手机上和备份里最长都是 3 秒 */
private val FadeMillis = listOf(200L, 500L, 1_000L, 2_000L, 3_000L)

/** 淡入淡出打开以后才列出要多久 */
@Composable
private fun BigFadeRows() {
    val repo = AppContainer.settingsRepo
    val playback = AutoSettingsSchema.playback
    val fade by repo.playbackFadeInFlow.collectAsStateWithLifecycle(initialValue = false)
    val crossfade by repo.playbackCrossfadeNextFlow.collectAsStateWithLifecycle(initialValue = false)
    BigEntrySwitch(playback.playbackFadeIn, repo.playbackFadeInFlow, repo::setPlaybackFadeIn)
    if (fade) {
        BigFadeRow(playback.playbackFadeInDurationMs, repo.playbackFadeInDurationMsFlow, repo::setPlaybackFadeInDurationMs)
        BigFadeRow(playback.playbackFadeOutDurationMs, repo.playbackFadeOutDurationMsFlow, repo::setPlaybackFadeOutDurationMs)
    }
    BigEntrySwitch(playback.playbackCrossfadeNext, repo.playbackCrossfadeNextFlow, repo::setPlaybackCrossfadeNext)
    if (crossfade) {
        BigFadeRow(playback.playbackCrossfadeInDurationMs, repo.playbackCrossfadeInDurationMsFlow, repo::setPlaybackCrossfadeInDurationMs)
        BigFadeRow(playback.playbackCrossfadeOutDurationMs, repo.playbackCrossfadeOutDurationMsFlow, repo::setPlaybackCrossfadeOutDurationMs)
    }
}

@Composable
private fun BigFadeRow(entry: AutoSettingEntry, stored: Flow<Long>, save: suspend (Long) -> Unit) {
    val scope = rememberStorageSafeScope()
    val current by stored.collectAsStateWithLifecycle(initialValue = 0L)
    BigChoiceRow(
        title = stringResource(entry.titleRes), options = FadeMillis.map { BigChoice(it, fadeLabel(it)) }, current = current,
        focusKey = "entry/${entry.titleRes}", value = fadeLabel(current), onSelect = { scope.launch { save(it) } }
    )
}

private fun fadeLabel(millis: Long): String = String.format(Locale.ROOT, "%.1f", millis / 1000f).removeSuffix(".0") + " s"

/** 会改变声音怎么输出的几项，改完要立刻通知播放器 */
@Composable
private fun BigOutputRows() {
    val screen = LocalBigScreen.current
    val repo = AppContainer.settingsRepo
    val playback = AutoSettingsSchema.playback
    val normalizing by repo.playbackVolumeNormalizationEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    BigEntrySwitch(playback.playbackVolumeNormalizationEnabled, repo.playbackVolumeNormalizationEnabledFlow) {
        PlayerManager.setPlaybackVolumeNormalizationEnabled(it)
    }
    if (normalizing) BigSpecChoice(playback.playbackLoudnessMaxBoostDb, PLAYBACK_LOUDNESS_MAX_BOOST_DB_OPTIONS.map { db ->
        BigChoice(db, if (db == 0) stringResource(CoreCommonR.string.settings_playback_loudness_max_boost_reduce_only) else formatLoudnessDb(db))
    })
    BigSpecSwitch(playback.compatiblePlaybackEnabled)
    BigEntrySwitch(playback.playbackHighResolutionOutputEnabled, repo.playbackHighResolutionOutputEnabledFlow) {
        PlayerManager.setPlaybackHighResolutionOutputEnabled(it)
        screen.tell(screen.context.getString(CoreCommonR.string.settings_restart_hint))
    }
    BigEntrySwitch(playback.usbExclusivePlayback, repo.usbExclusivePlaybackFlow) {
        if (PlayerManager.beginUsbExclusiveToggleTransitionFromUi(it)) repo.setUsbExclusivePlayback(it)
    }
}

/** 现成的音效预设，想自己调的进均衡器 */
@Composable
internal fun BigPresetRow(panels: BigPanelState = LocalBigScreen.current.panels, icon: ImageVector? = null) {
    val settings by PlayerManager.audioEffectsSettingsFlow.collectAsStateWithLifecycle()
    val output by PlayerManager.audioEffectsOutputFlow.collectAsStateWithLifecycle()
    val profile = settings.profileFor(output.route, output.deviceKey)
    val custom = stringResource(AppR.string.audio_effects_preset_custom)
    val options = listOf(BigChoice(PresetOff, stringResource(AppR.string.audio_effects_off))) +
        settings.userPresets.map { BigChoice(it.id, it.name) } +
        AudioEffectsBuiltInPresets.map { preset -> BigChoice(preset.id, audioEffectsPresetNameRes(preset.id)?.let { stringResource(it) } ?: preset.id) }
    val current = if (profile.enabled) profile.presetId else PresetOff
    BigChoiceRow(
        title = stringResource(AppR.string.audio_effects_presets_title),
        options = options,
        current = current,
        focusKey = "sound_preset",
        value = options.firstOrNull { it.value == current }?.label ?: custom,
        panels = panels,
        icon = icon,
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
internal fun BigSpeedRow(panels: BigPanelState = LocalBigScreen.current.panels, icon: ImageVector? = null) {
    val speed by AppContainer.settingsRepo.playbackSpeedFlow.collectAsStateWithLifecycle(initialValue = 1f)
    BigChoiceRow(
        title = stringResource(AppR.string.audio_effects_speed),
        options = Speeds.map { BigChoice(it, speedLabel(it)) },
        current = Speeds.firstOrNull { abs(it - speed) < 0.005f } ?: speed,
        focusKey = "speed",
        value = speedLabel(speed),
        panels = panels,
        icon = icon,
        onSelect = { PlayerManager.setPlaybackSpeed(it) }
    )
}

private fun speedLabel(speed: Float): String = String.format(Locale.ROOT, "%.2f", speed).trimEnd('0').trimEnd('.') + "×"

@Composable
internal fun BigQualityRows() {
    val repo = AppContainer.settingsRepo
    val youTubeEnabled by repo.youtubeEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    val sameOnMobile by repo.mobileDataFollowDefaultAudioQualityFlow.collectAsStateWithLifecycle(initialValue = true)
    BigQualityRow(AppR.string.platform_netease, AudioQualityPlatform.Netease, repo.audioQualityFlow, repo::setAudioQuality)
    BigQualityRow(AppR.string.platform_bilibili, AudioQualityPlatform.Bilibili, repo.biliAudioQualityFlow, repo::setBiliAudioQuality)
    if (youTubeEnabled) BigQualityRow(
        CoreCommonR.string.library_tab_youtube_music, AudioQualityPlatform.YouTube, repo.youtubeAudioQualityFlow, repo::setYouTubeAudioQuality
    )
    BigEntrySwitch(
        AutoSettingsSchema.audioQuality.mobileDataFollowDefaultAudioQuality,
        repo.mobileDataFollowDefaultAudioQualityFlow, repo::setMobileDataFollowDefaultAudioQuality
    )
    if (sameOnMobile) return
    BigQualityRow(
        CoreCommonR.string.settings_mobile_data_netease_audio_quality, AudioQualityPlatform.Netease,
        repo.mobileDataNeteaseAudioQualityFlow, repo::setMobileDataNeteaseAudioQuality
    )
    BigQualityRow(
        CoreCommonR.string.settings_mobile_data_bili_audio_quality, AudioQualityPlatform.Bilibili,
        repo.mobileDataBiliAudioQualityFlow, repo::setMobileDataBiliAudioQuality
    )
    if (youTubeEnabled) BigQualityRow(
        CoreCommonR.string.settings_mobile_data_youtube_audio_quality, AudioQualityPlatform.YouTube,
        repo.mobileDataYouTubeAudioQualityFlow, repo::setMobileDataYouTubeAudioQuality
    )
}

@Composable
private fun BigQualityRow(@StringRes titleRes: Int, platform: AudioQualityPlatform, stored: Flow<String>, save: suspend (String) -> Unit) {
    val screen = LocalBigScreen.current
    val selected by stored.collectAsStateWithLifecycle(initialValue = "")
    BigChoiceRow(
        title = stringResource(titleRes),
        options = platform.options.map { (key, label) -> BigChoice(key, stringResource(label)) },
        current = selected,
        focusKey = "quality/$titleRes",
        onSelect = { quality ->
            screen.scope.launch { save(quality) }
            platform.noticeFor(quality)?.let { screen.tell(screen.context.getString(it)) }
        }
    )
}
