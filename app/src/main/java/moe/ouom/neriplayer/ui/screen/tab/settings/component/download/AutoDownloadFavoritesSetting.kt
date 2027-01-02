package moe.ouom.neriplayer.ui.screen.tab.settings.component.download

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.favorite.downloadExistingFavorites
import moe.ouom.neriplayer.core.download.favorite.notDownloaded
import moe.ouom.neriplayer.core.download.resource.AutomaticDownloadSpace
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.local.playlist.withoutLocalCopies
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecSwitchItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton

@Composable
internal fun AutoDownloadFavoritesSetting(
    loadExisting: suspend (Context) -> List<SongItem> = ::loadFavoritesToDownload,
    download: (Context, List<SongItem>) -> Unit = ::downloadExistingFavorites
) {
    val setting = AutoSettingsSchema.download.autoDownloadFavoritesEnabled
    val repository = rememberAutoSettingSpecRepository()
    val enabled by remember(repository) { repository.flow(setting) }.collectAsState(setting.defaultValue)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // 用户可能刚从别的应用清完空间回来，后台也可能刚停下或恢复下载
    val short by produceState(false, enabled, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            AutomaticDownloadSpace.heldSongKeys.collect { value = enabled && withContext(Dispatchers.IO) { AutomaticDownloadSpace.isShort() } }
        }
    }
    AutoSettingSpecSwitchItem(
        setting = setting,
        repository = repository,
        supportingContent = { AutoDownloadFavoritesStatus(short) },
        afterCheckedChange = rememberExistingFavoritesPrompt(loadExisting, download)
    )
}

@Composable
internal fun AutoDownloadFavoritesStatus(short: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(CoreCommonR.string.settings_auto_download_favorites_desc))
        if (short) {
            Text(stringResource(CoreCommonR.string.download_automatic_paused_space, AutomaticDownloadSpace.MINIMUM_FREE_GB))
        }
    }
}

/** 开关打开以后问一句要不要把已有的也下载；返回的函数在开关改变后调用 */
@Composable
internal fun rememberExistingFavoritesPrompt(
    loadExisting: suspend (Context) -> List<SongItem> = ::loadFavoritesToDownload,
    download: (Context, List<SongItem>) -> Unit = ::downloadExistingFavorites
): (Boolean) -> Unit {
    val context = LocalContext.current.applicationContext
    var checkExisting by remember { mutableStateOf(false) }
    var existing by remember { mutableStateOf(emptyList<SongItem>()) }

    LaunchedEffect(checkExisting) {
        existing = if (checkExisting) loadExisting(context) else emptyList()
    }

    if (existing.isNotEmpty()) {
        ExistingFavoritesDialog(
            count = existing.size,
            onDownload = {
                download(context, existing)
                checkExisting = false
            },
            onSkip = { checkExisting = false }
        )
    }
    return remember { { enabled: Boolean -> checkExisting = enabled } }
}

@Composable
private fun ExistingFavoritesDialog(count: Int, onDownload: () -> Unit, onSkip: () -> Unit) {
    MiuixSettingsDialog(
        onDismissRequest = onSkip,
        title = { Text(stringResource(CoreCommonR.string.settings_auto_download_favorites_existing_title)) },
        text = {
            DialogMessage(
                pluralStringResource(
                    CoreCommonR.plurals.settings_auto_download_favorites_existing_message,
                    count,
                    count
                )
            )
        },
        confirmButton = {
            MiuixSettingsTextButton(onClick = onDownload) {
                Text(stringResource(CoreCommonR.string.settings_auto_download_favorites_existing_confirm))
            }
        },
        dismissButton = {
            MiuixSettingsTextButton(onClick = onSkip) {
                Text(stringResource(CoreCommonR.string.settings_auto_download_favorites_existing_skip))
            }
        }
    )
}

private suspend fun loadFavoritesToDownload(context: Context): List<SongItem> = withContext(Dispatchers.IO) {
    val repository = LocalPlaylistRepository.getInstance(context)
    if (!repository.awaitInitialized()) return@withContext emptyList()
    val playlists = repository.playlists.value
    FavoritesPlaylist.firstOrNull(playlists, context)?.songs.orEmpty().notDownloaded().withoutLocalCopies(context, playlists)
}
