package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingSwitchRow
import moe.ouom.neriplayer.ui.screen.tab.settings.playback.PlaybackControlLayoutSettings

/** Both belong to the big cover: the vinyl style locks them and keeps the stored choices. */
@Composable
internal fun CoverPageSwitches(repository: AutoSettingsRepository, vinyl: Boolean, scope: CoroutineScope) {
    val immersiveMode by repository.nowPlayingImmersiveModeFlow.collectAsState(initial = false)
    val locked = if (vinyl) stringResource(CoreCommonR.string.settings_nowplaying_style_vinyl_lock) else null
    SettingSwitchRow(
        key = AutoSettingsKeys.NOW_PLAYING_IMMERSIVE_MODE,
        checked = immersiveMode && !vinyl,
        onCheckedChange = { enabled -> scope.launch { repository.setNowPlayingImmersiveMode(enabled) } },
        blockedReason = locked
    )
    CoverLyricsSwitch(repository, immersiveMode, vinyl, locked, scope)
}

/** Cover lyrics give way to immersive mode; leaving it brings the stored choice back. */
@Composable
private fun CoverLyricsSwitch(
    repository: AutoSettingsRepository,
    immersiveMode: Boolean,
    vinyl: Boolean,
    locked: String?,
    scope: CoroutineScope
) {
    val lyricsEnabled by repository.nowPlayingCoverLyricsEnabledFlow.collectAsState(initial = true)
    val state = resolveCoverLyricsSwitchState(lyricsEnabled, immersiveMode || vinyl)
    SettingSwitchRow(
        key = AutoSettingsKeys.NOW_PLAYING_COVER_LYRICS_ENABLED,
        checked = state.checked,
        onCheckedChange = { enabled -> scope.launch { repository.setNowPlayingCoverLyricsEnabled(enabled) } },
        blockedReason = locked,
        enabled = state.enabled
    )
}

internal data class CoverLyricsSwitchState(
    val checked: Boolean,
    val enabled: Boolean
)

internal fun resolveCoverLyricsSwitchState(
    lyricsEnabled: Boolean,
    immersiveMode: Boolean
): CoverLyricsSwitchState = CoverLyricsSwitchState(
    // 沉浸模式只锁定显示状态，退出后恢复保存的封面歌词偏好
    checked = lyricsEnabled && !immersiveMode,
    enabled = !immersiveMode
)

/** The bar under the player and where the playback buttons sit. */
@Composable
internal fun NowPlayingControlSettings(
    autoSettingsRepository: AutoSettingsRepository,
    settingsRepository: SettingsRepository,
    scope: CoroutineScope
) {
    val dockEnabled by autoSettingsRepository.nowPlayingToolbarDockEnabledFlow.collectAsState(initial = true)
    val layout by settingsRepository.playbackControlLayoutPreferencesFlow
        .collectAsState(initial = settingsRepository.defaultPlaybackControlLayoutPreferences)
    val dock = resolveToolbarDockSwitchState(dockEnabled, layout.nowPlayingPlacement.placesControlsAtBottom)
    SettingSwitchRow(
        key = AutoSettingsKeys.NOWPLAYING_TOOLBAR_DOCK_ENABLED,
        checked = dock.checked,
        onCheckedChange = { enabled ->
            scope.launch { autoSettingsRepository.setNowPlayingToolbarDockEnabled(enabled) }
        },
        description = toolbarDockExplanation(dock.showExplanation),
        enabled = dock.enabled
    )
    PlaybackToolbarSetting(settingsRepository, scope)
    PlaybackControlLayoutSettings(
        preferences = layout,
        onPreferencesChange = { preferences ->
            scope.launch { settingsRepository.setPlaybackControlLayoutPreferences(preferences) }
        }
    )
}

@Composable
private fun toolbarDockExplanation(show: Boolean): String? =
    if (show) stringResource(CoreCommonR.string.settings_nowplaying_toolbar_dock_disabled_by_control_position) else null

internal data class ToolbarDockSwitchState(
    val checked: Boolean,
    val enabled: Boolean,
    val showExplanation: Boolean
)

internal fun resolveToolbarDockSwitchState(
    toolbarDockEnabled: Boolean,
    controlsAtBottom: Boolean
): ToolbarDockSwitchState = ToolbarDockSwitchState(
    checked = toolbarDockEnabled && !controlsAtBottom,
    enabled = !controlsAtBottom,
    showExplanation = controlsAtBottom
)
