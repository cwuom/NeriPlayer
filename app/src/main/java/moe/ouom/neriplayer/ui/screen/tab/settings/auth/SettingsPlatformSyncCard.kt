package moe.ouom.neriplayer.ui.screen.tab.settings.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ksp.annotations.AutoSettingSpec
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecSwitchItem

@Composable
internal fun SettingsPlatformSyncCard(
    neteaseSignedIn: Boolean,
    biliSignedIn: Boolean,
    serverConfigured: Boolean = false,
    highlightTargetId: String? = null,
    highlightPulse: Int = 0,
    onHighlightFinished: (() -> Unit)? = null
) {
    SettingsAccountCardSurface(modifier = Modifier.testTag("settingsPlatformSyncCard")) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = stringResource(CoreCommonR.string.settings_cross_platform_sync_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(CoreCommonR.string.settings_cross_platform_sync_desc),
                modifier = Modifier.padding(bottom = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            PlatformSyncSwitch(
                setting = AutoSettingsSchema.playback.neteasePlayHistorySyncEnabled,
                enabled = neteaseSignedIn,
                disabledDescriptionRes = CoreCommonR.string.settings_play_history_sync_sign_in_required,
                highlightTargetId = highlightTargetId,
                highlightPulse = highlightPulse,
                onHighlightFinished = onHighlightFinished
            )
            PlatformSyncSwitch(
                setting = AutoSettingsSchema.playback.biliPlayHistorySyncEnabled,
                enabled = biliSignedIn,
                disabledDescriptionRes = CoreCommonR.string.settings_play_history_sync_sign_in_required,
                highlightTargetId = highlightTargetId,
                highlightPulse = highlightPulse,
                onHighlightFinished = onHighlightFinished
            )
            PlatformSyncSwitch(
                setting = AutoSettingsSchema.playback.serverPlayHistorySyncEnabled,
                enabled = serverConfigured,
                disabledDescriptionRes = CoreCommonR.string.settings_play_history_sync_server_required,
                highlightTargetId = highlightTargetId,
                highlightPulse = highlightPulse,
                onHighlightFinished = onHighlightFinished
            )
            FavoriteTargetSetting(
                highlightTargetId = highlightTargetId,
                highlightPulse = highlightPulse,
                onHighlightFinished = onHighlightFinished
            )
            PlatformSyncSwitch(
                setting = AutoSettingsSchema.playback.neteasePlaylistSyncEnabled,
                testTag = "settingsNeteasePlaylistSync",
                enabled = neteaseSignedIn,
                disabledDescriptionRes = CoreCommonR.string.settings_play_history_sync_sign_in_required,
                highlightTargetId = highlightTargetId,
                highlightPulse = highlightPulse,
                onHighlightFinished = onHighlightFinished
            )
        }
    }
}

@Composable
private fun PlatformSyncSwitch(
    setting: AutoSettingSpec<Boolean>,
    enabled: Boolean,
    disabledDescriptionRes: Int,
    highlightTargetId: String?,
    highlightPulse: Int,
    onHighlightFinished: (() -> Unit)?,
    testTag: String = "settingsPlayHistorySync:${setting.key}"
) {
    val description = if (enabled) setting.descriptionRes else disabledDescriptionRes
    AutoSettingSpecSwitchItem(
        setting = setting,
        modifier = Modifier.testTag(testTag),
        enabled = enabled,
        supportingContent = { Text(stringResource(description)) },
        highlightTargetId = highlightTargetId,
        highlightPulse = highlightPulse,
        onHighlightFinished = onHighlightFinished
    )
}
