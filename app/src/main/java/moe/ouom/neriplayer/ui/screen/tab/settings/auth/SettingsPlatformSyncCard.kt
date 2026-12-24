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
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecSwitchItem

/** [hideSignedOutPlatforms] 为 true 时不显示没登录的网易云和 B 站，海外用户用不上这些开关 */
@Composable
internal fun SettingsPlatformSyncCard(
    neteaseSignedIn: Boolean,
    biliSignedIn: Boolean,
    serverConfigured: Boolean = false,
    hideSignedOutPlatforms: Boolean = false
) {
    val showNetease = neteaseSignedIn || !hideSignedOutPlatforms
    val showBili = biliSignedIn || !hideSignedOutPlatforms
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
            if (showNetease) AccountSyncSwitch(AutoSettingsSchema.playback.neteasePlayHistorySyncEnabled, neteaseSignedIn)
            if (showBili) AccountSyncSwitch(AutoSettingsSchema.playback.biliPlayHistorySyncEnabled, biliSignedIn)
            PlatformSyncSwitch(
                setting = AutoSettingsSchema.playback.serverPlayHistorySyncEnabled,
                enabled = serverConfigured,
                disabledDescriptionRes = CoreCommonR.string.settings_play_history_sync_server_required
            )
            ServerFavoriteSyncSwitch(enabled = serverConfigured)
            FavoriteTargetSetting(hideUnusedNetease = !showNetease)
            if (showNetease) AccountSyncSwitch(
                setting = AutoSettingsSchema.playback.neteasePlaylistSyncEnabled,
                signedIn = neteaseSignedIn,
                testTag = "settingsNeteasePlaylistSync"
            )
        }
    }
}

/** 海外用户没登录的平台不显示同步开关，设置搜索里也不该出现 */
internal fun signedOutSyncSettingKeys(signedOut: Set<LibraryTab>): Set<String> = buildSet {
    if (LibraryTab.NETEASE in signedOut) {
        add(AutoSettingsSchema.playback.neteasePlayHistorySyncEnabled.key)
        add(AutoSettingsSchema.playback.neteasePlaylistSyncEnabled.key)
    }
    if (LibraryTab.BILI in signedOut) add(AutoSettingsSchema.playback.biliPlayHistorySyncEnabled.key)
}

@Composable
private fun AccountSyncSwitch(
    setting: AutoSettingSpec<Boolean>,
    signedIn: Boolean,
    testTag: String = "settingsPlayHistorySync:${setting.key}"
) = PlatformSyncSwitch(
    setting = setting,
    enabled = signedIn,
    disabledDescriptionRes = CoreCommonR.string.settings_play_history_sync_sign_in_required,
    testTag = testTag
)

@Composable
private fun PlatformSyncSwitch(
    setting: AutoSettingSpec<Boolean>,
    enabled: Boolean,
    disabledDescriptionRes: Int,
    testTag: String = "settingsPlayHistorySync:${setting.key}"
) {
    val description = if (enabled) setting.descriptionRes else disabledDescriptionRes
    AutoSettingSpecSwitchItem(
        setting = setting,
        modifier = Modifier.testTag(testTag),
        enabled = enabled,
        supportingContent = { Text(stringResource(description)) }
    )
}
