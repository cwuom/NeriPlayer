package moe.ouom.neriplayer.ui.bigscreen.settings

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.playlist.favorites.NeteaseFavoriteSyncResult
import moe.ouom.neriplayer.data.model.auth.SavedCookieAuthState
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.labelRes
import moe.ouom.neriplayer.ui.viewmodel.auth.BiliAuthViewModel
import moe.ouom.neriplayer.ui.viewmodel.debug.NeteaseAuthViewModel

/** 播放记录和喜欢往各平台写的开关；没登录的平台不列出来 */
@Composable
internal fun BigPlatformSyncRows() {
    val netease: NeteaseAuthViewModel = viewModel()
    val bili: BiliAuthViewModel = viewModel()
    LaunchedEffect(netease, bili) {
        netease.refreshAuthHealth()
        bili.refreshAuthHealth()
    }
    val neteaseUi by netease.uiState.collectAsStateWithLifecycle()
    val biliUi by bili.uiState.collectAsStateWithLifecycle()
    val servers by AppContainer.subsonicAccounts.profiles.collectAsStateWithLifecycle()
    val playback = AutoSettingsSchema.playback
    if (neteaseUi.health.state == SavedCookieAuthState.Valid) {
        BigSpecSwitch(playback.neteasePlayHistorySyncEnabled)
        BigFavoriteTargetRow()
        BigSpecSwitch(playback.neteasePlaylistSyncEnabled)
    }
    if (biliUi.health.state == SavedCookieAuthState.Valid) BigSpecSwitch(playback.biliPlayHistorySyncEnabled)
    if (servers.isNotEmpty()) {
        BigSpecSwitch(playback.serverPlayHistorySyncEnabled)
        BigSpecSwitch(playback.serverFavoriteSyncEnabled)
    }
}

/** 选好以后马上同步一次，结果用提示说出来 */
@Composable
private fun BigFavoriteTargetRow() {
    val screen = LocalBigScreen.current
    val sync = remember { AppContainer.neteaseFavoriteSync }
    val target by AppContainer.settingsRepo.favoriteTargetFlow.collectAsStateWithLifecycle(FavoriteTarget.LOCAL)
    BigChoiceRow(
        title = stringResource(CoreCommonR.string.favorite_target_title),
        summary = stringResource(CoreCommonR.string.favorite_target_sync_description),
        options = FavoriteTarget.entries.map { BigChoice(it, stringResource(it.labelRes())) },
        current = target,
        focusKey = "favorite_target",
        onSelect = { selected ->
            screen.scope.launch {
                sync.setTarget(selected)
                if (selected != FavoriteTarget.LOCAL) screen.tell(favoriteSyncMessage(screen.context.resources, sync.refresh(retrySkipped = true)))
            }
        }
    )
}

internal fun favoriteSyncMessage(resources: Resources, result: NeteaseFavoriteSyncResult): String = when (result) {
    NeteaseFavoriteSyncResult.Failed -> resources.getString(CoreCommonR.string.favorite_netease_sync_failed)
    is NeteaseFavoriteSyncResult.Synced ->
        if (result.pending == 0) resources.getString(CoreCommonR.string.favorite_netease_sync_complete)
        else resources.getQuantityString(CoreCommonR.plurals.favorite_netease_sync_pending, result.pending, result.pending)
}
