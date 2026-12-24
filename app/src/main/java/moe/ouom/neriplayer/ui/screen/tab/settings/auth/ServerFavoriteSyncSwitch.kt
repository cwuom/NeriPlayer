package moe.ouom.neriplayer.ui.screen.tab.settings.auth

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.playlist.favorites.ServerFavoriteSync
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecSwitchItem

/** 账号页和服务器的「喜欢」页共用；说明文字会换成正在同步、上次失败或等用户决定。已经打开的开关在删掉服务器后仍能关上 */
@Composable
internal fun ServerFavoriteSyncSwitch(enabled: Boolean) {
    val setting = AutoSettingsSchema.playback.serverFavoriteSyncEnabled
    val on by remember { AppContainer.settingsRepo.settingFlow(setting) }.collectAsStateWithLifecycle(false)
    val sync = remember { AppContainer.serverFavoriteSync }
    val status by sync.status.collectAsStateWithLifecycle()
    AutoSettingSpecSwitchItem(
        setting = setting,
        modifier = Modifier.testTag("settingsServerFavoriteSync"),
        enabled = enabled || on,
        supportingContent = { Text(stringResource(serverFavoriteSyncDescription(enabled, status))) }
    )
}

internal fun serverFavoriteSyncDescription(enabled: Boolean, status: ServerFavoriteSync.Status): Int = when {
    !enabled -> CoreCommonR.string.settings_play_history_sync_server_required
    status == ServerFavoriteSync.Status.SYNCING -> CoreCommonR.string.settings_server_favorite_sync_running
    status == ServerFavoriteSync.Status.HELD -> CoreCommonR.string.settings_server_favorite_sync_held
    status == ServerFavoriteSync.Status.FAILED -> CoreCommonR.string.settings_server_favorite_sync_failed
    else -> AutoSettingsSchema.playback.serverFavoriteSyncEnabled.descriptionRes
}
