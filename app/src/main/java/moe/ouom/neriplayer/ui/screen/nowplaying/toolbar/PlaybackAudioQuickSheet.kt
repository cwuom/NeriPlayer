package moe.ouom.neriplayer.ui.screen.nowplaying.toolbar

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.playback.PlaybackSoundState
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsOutput
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSettings
import moe.ouom.neriplayer.data.model.playback.effects.profileFor
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.overlay.SheetHeader
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.screen.nowplaying.rememberNowPlayingAudioOutput
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.AudioEffectsEditor
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.AudioEffectsNote
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.AudioEffectsPresetPicker
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.AudioEffectsSection
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.AudioEffectsSpeedControls
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.AudioEffectsStatusLine
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.AudioEffectsSwitchRow
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.LocalAudioEffectsSectionEnabled
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.labelRes
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.SpatialAudioSettings
import moe.ouom.neriplayer.R as AppR

internal enum class PlaybackAudioPanel { SPEED, EFFECTS }

/** 页面持有面板，收起「更多」或工具栏重新布局都不打断调节。 */
@Composable
internal fun rememberPlaybackAudioPanel(sound: PlaybackSoundState, enabled: Boolean): (PlaybackAudioPanel) -> Unit {
    if (!enabled) return {}
    var panel by rememberSaveable { mutableStateOf<PlaybackAudioPanel?>(null) }
    panel?.let { PlaybackAudioQuickSheet(it, sound) { panel = null } }
    return { panel = it }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaybackAudioQuickSheet(panel: PlaybackAudioPanel, sound: PlaybackSoundState, dismiss: () -> Unit) {
    val settings by PlayerManager.audioEffectsSettingsFlow.collectAsStateWithLifecycle()
    val output by PlayerManager.audioEffectsOutputFlow.collectAsStateWithLifecycle()
    val editor = remember(output) { AudioEffectsEditor(output.route, output.deviceKey) }
    val casting = rememberNowPlayingAudioOutput().isCastingActive
    DensityScaledModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier.fillMaxWidth().bottomSheetScrollGuard()
                .verticalScroll(rememberScrollState()).padding(bottom = 24.dp)
        ) {
            when (panel) {
                PlaybackAudioPanel.SPEED -> {
                    val room = AppContainer.lanListenTogether.state.collectAsStateWithLifecycle()
                    val lanActive by remember(room) { derivedStateOf { room.value.active } }
                    val repo = AppContainer.settingsRepo
                    val usb by repo.usbExclusivePlaybackFlow.collectAsStateWithLifecycle(initialValue = false)
                    val highRes by repo.playbackHighResolutionOutputEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
                    SheetHeader(title = stringResource(AppR.string.audio_effects_tab_speed))
                    when {
                        lanActive -> AudioEffectsNote(stringResource(AppR.string.audio_quick_speed_lan))
                        casting -> AudioEffectsNote(stringResource(AppR.string.audio_quick_cast))
                        usb -> AudioEffectsNote(stringResource(AppR.string.audio_effects_speed_usb_note))
                        highRes -> AudioEffectsNote(stringResource(AppR.string.audio_quick_speed_hires))
                    }
                    QuickSpeedControls(settings, sound, editor, lanActive)
                }
                PlaybackAudioPanel.EFFECTS -> {
                    SheetHeader(
                        title = stringResource(AppR.string.audio_effects_tab_presets),
                        subtitle = stringResource(
                            AppR.string.audio_effects_route_format,
                            output.displayName ?: stringResource(output.route.labelRes())
                        )
                    )
                    if (casting) {
                        AudioEffectsNote(stringResource(AppR.string.audio_quick_cast))
                    } else {
                        val stats by PlayerManager.audioEffectsStatsFlow.collectAsStateWithLifecycle()
                        AudioEffectsStatusLine(stats)
                    }
                    QuickPresetControls(settings, output, editor)
                    if (!casting) SpatialAudioSettings()
                }
            }
        }
    }
}

@Composable
internal fun QuickSpeedControls(
    settings: AudioEffectsSettings,
    sound: PlaybackSoundState,
    editor: AudioEffectsEditor,
    lanActive: Boolean
) {
    AudioEffectsSwitchRow(
        title = stringResource(AppR.string.audio_effects_section_switch_speed),
        description = when {
            !settings.speedEnabled -> stringResource(AppR.string.audio_effects_section_switch_speed_desc)
            settings.speedPitchLinked -> stringResource(AppR.string.audio_effects_speed_pitch_linked)
            else -> null
        },
        checked = settings.speedEnabled,
        enabled = !lanActive,
        onCheckedChange = { editor.setSectionEnabled(AudioEffectsSection.SPEED, it, settings, sound) }
    )
    val editable = settings.speedEnabled && !lanActive
    // 进入房间时同时撤掉尚未提交的滑动和数值输入框。
    key(editable) {
        CompositionLocalProvider(LocalAudioEffectsSectionEnabled provides editable) {
            AudioEffectsSpeedControls(sound, settings, editor)
        }
    }
}

@Composable
internal fun QuickPresetControls(settings: AudioEffectsSettings, output: AudioEffectsOutput, editor: AudioEffectsEditor) {
    val profile = settings.profileFor(output.route, output.deviceKey)
    AudioEffectsSwitchRow(
        title = stringResource(AppR.string.audio_effects_master),
        description = null,
        checked = profile.enabled,
        onCheckedChange = { enabled -> editor.profile { it.copy(enabled = enabled) } }
    )
    key(output, settings.perOutputEnabled, output.deviceKey in settings.deviceProfiles) {
        AudioEffectsPresetPicker(settings, profile, editor)
    }
}
