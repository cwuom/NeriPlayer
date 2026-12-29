package moe.ouom.neriplayer.ui.screen.tab.settings.cards

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.BluetoothAudio
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.ui.screen.tab.settings.component.LazyAnimatedVisibility
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingSwitchRow
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.DurationSliderListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.PlaybackBackgroundRecoveryItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.PlaybackLoudnessMaxBoostSetting
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.PlaybackLoudnessSourceOffsetsSetting
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.PlaybackServiceIdleShutdownSetting
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.VolumeBalanceSliderListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat.HeartbeatIntroCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsCard
import moe.ouom.neriplayer.ui.settings.AutoSettingsSwitchItems

internal val PlaybackCards: Map<SettingsCard, SettingsCardContent> = mapOf(
    SettingsCard.PlaybackSession to { SessionCard(it) },
    SettingsCard.PlaybackTransitions to { TransitionsCard(it) },
    SettingsCard.PlaybackOutput to { OutputCard(it) },
    SettingsCard.PlaybackOtherApps to { OtherAppsCard(it) },
    SettingsCard.PlaybackSegments to { SegmentsCard(it) },
    SettingsCard.PlaybackHeartbeat to {
        HeartbeatIntroCard()
        AutoSettingsSwitchItems(it.preferences, it.scope, AutoSettingsKeys.DISLIKE_LIST_IN_PLAYBACK_ENABLED)
    }
)

@Composable
private fun SessionCard(context: SettingsCardContext) {
    val continuity = context.bindings.state.playback.playbackContinuity
    val actions = context.bindings.playbackActions
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_card_playback_session),
        description = stringResource(CoreCommonR.string.settings_card_playback_session_desc)
    )
    SettingSwitchRow(
        key = AutoSettingsKeys.KEEP_LAST_PLAYBACK_PROGRESS,
        checked = continuity.keepLastPlaybackProgress,
        onCheckedChange = actions.onKeepLastPlaybackProgressChange,
        icon = Icons.Outlined.History
    )
    SettingSwitchRow(
        key = AutoSettingsKeys.REMEMBER_LONG_FORM_PLAYBACK_PROGRESS,
        checked = continuity.rememberLongFormPlaybackProgress,
        onCheckedChange = actions.onRememberLongFormPlaybackProgressChange,
        icon = Icons.Outlined.Bookmark
    )
    SettingSwitchRow(
        key = AutoSettingsKeys.KEEP_PLAYBACK_MODE_STATE,
        checked = continuity.keepPlaybackModeState,
        onCheckedChange = actions.onKeepPlaybackModeStateChange,
        icon = Icons.Outlined.Tune
    )
    SettingSwitchRow(
        key = AutoSettingsKeys.PLAYBACK_SLEEP_TIMER_FINISH_CURRENT_ON_EXPIRY,
        checked = continuity.sleepTimerFinishCurrentOnExpiry,
        onCheckedChange = actions.onSleepTimerFinishCurrentOnExpiryChange,
        icon = Icons.Outlined.Timer
    )
}

@Composable
private fun TransitionsCard(context: SettingsCardContext) {
    val fade = context.bindings.state.playback.playbackFade
    val actions = context.bindings.playbackActions
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_card_playback_transitions),
        description = stringResource(CoreCommonR.string.settings_card_playback_transitions_desc)
    )
    SettingSwitchRow(
        key = AutoSettingsKeys.PLAYBACK_FADE_IN,
        checked = fade.playbackFadeIn,
        onCheckedChange = actions.onPlaybackFadeInChange,
        icon = Icons.Outlined.GraphicEq
    )
    DurationSliders(visible = fade.playbackFadeIn) {
        DurationSliderListItem(
            title = stringResource(CoreCommonR.string.settings_playback_fade_in_duration),
            durationMs = fade.playbackFadeInDurationMs,
            onDurationChange = actions.onPlaybackFadeInDurationMsChange
        )
        DurationSliderListItem(
            title = stringResource(CoreCommonR.string.settings_playback_fade_out_duration),
            durationMs = fade.playbackFadeOutDurationMs,
            onDurationChange = actions.onPlaybackFadeOutDurationMsChange
        )
    }
    SettingSwitchRow(
        key = AutoSettingsKeys.PLAYBACK_CROSSFADE_NEXT,
        checked = fade.playbackCrossfadeNext,
        onCheckedChange = actions.onPlaybackCrossfadeNextChange,
        icon = Icons.Outlined.Sync
    )
    DurationSliders(visible = fade.playbackCrossfadeNext) {
        DurationSliderListItem(
            title = stringResource(CoreCommonR.string.settings_playback_crossfade_in_duration),
            durationMs = fade.playbackCrossfadeInDurationMs,
            onDurationChange = actions.onPlaybackCrossfadeInDurationMsChange
        )
        DurationSliderListItem(
            title = stringResource(CoreCommonR.string.settings_playback_crossfade_out_duration),
            durationMs = context.bindings.state.playback.playbackOutput.playbackCrossfadeOutDurationMs,
            onDurationChange = actions.onPlaybackCrossfadeOutDurationMsChange
        )
    }
}

@Composable
private fun DurationSliders(visible: Boolean, content: @Composable () -> Unit) {
    LazyAnimatedVisibility(visible = visible) {
        Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) { content() }
    }
}

@Composable
private fun OutputCard(context: SettingsCardContext) {
    val output = context.bindings.state.playback.playbackOutput
    val actions = context.bindings.playbackActions
    val normalize = output.playbackVolumeNormalizationEnabled
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_playback_section_audio_output),
        description = stringResource(CoreCommonR.string.settings_card_playback_output_desc)
    )
    SettingSwitchRow(
        key = AutoSettingsKeys.PLAYBACK_HIGH_RESOLUTION_OUTPUT_ENABLED,
        checked = output.playbackHighResolutionOutputEnabled,
        onCheckedChange = actions.onPlaybackHighResolutionOutputEnabledChange,
        icon = Icons.Outlined.HighQuality
    )
    AutoSettingsSwitchItems(context.preferences, context.scope, AutoSettingsKeys.COMPATIBLE_PLAYBACK_ENABLED)
    SettingSwitchRow(
        key = AutoSettingsKeys.PLAYBACK_VOLUME_NORMALIZATION_ENABLED,
        checked = normalize,
        onCheckedChange = actions.onPlaybackVolumeNormalizationEnabledChange,
        icon = Icons.Outlined.BarChart
    )
    PlaybackLoudnessMaxBoostSetting(repository = context.preferences, enabled = normalize)
    PlaybackLoudnessSourceOffsetsSetting(repository = context.preferences, enabled = normalize)
    VolumeBalanceSliderListItem(
        balance = output.playbackVolumeBalance,
        onBalanceChange = actions.onPlaybackVolumeBalanceChange
    )
}

@Composable
private fun OtherAppsCard(context: SettingsCardContext) {
    val state = context.bindings.state.playback
    val actions = context.bindings.playbackActions
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_card_playback_other_apps),
        description = stringResource(CoreCommonR.string.settings_card_playback_other_apps_desc)
    )
    SettingSwitchRow(
        key = AutoSettingsKeys.ALLOW_MIXED_PLAYBACK,
        checked = state.playbackSources.allowMixedPlayback,
        onCheckedChange = actions.onAllowMixedPlaybackChange,
        icon = Icons.AutoMirrored.Outlined.VolumeUp
    )
    SettingSwitchRow(
        key = AutoSettingsKeys.PREEMPT_AUDIO_FOCUS,
        checked = state.playbackSources.preemptAudioFocus,
        onCheckedChange = actions.onPreemptAudioFocusChange,
        icon = Icons.Outlined.Headphones
    )
    SettingSwitchRow(
        key = AutoSettingsKeys.STOP_ON_BLUETOOTH_DISCONNECT,
        checked = state.playbackContinuity.stopOnBluetoothDisconnect,
        onCheckedChange = actions.onStopOnBluetoothDisconnectChange,
        icon = Icons.Outlined.BluetoothAudio
    )
    PlaybackServiceIdleShutdownSetting(repository = context.preferences)
    PlaybackBackgroundRecoveryItem()
}

@Composable
private fun SegmentsCard(context: SettingsCardContext) {
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_card_playback_segments),
        description = stringResource(CoreCommonR.string.settings_card_playback_segments_desc)
    )
    AutoSettingsSwitchItems(
        context.preferences,
        context.scope,
        AutoSettingsKeys.BILI_SPONSOR_BLOCK_ENABLED,
        AutoSettingsKeys.BILI_SKIP_SEGMENT_PROMPT_ENABLED
    )
}
