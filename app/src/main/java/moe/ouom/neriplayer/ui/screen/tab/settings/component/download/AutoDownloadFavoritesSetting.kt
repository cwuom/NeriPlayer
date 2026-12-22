package moe.ouom.neriplayer.ui.screen.tab.settings.component.download

import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.favorite.notDownloaded
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecSwitchItem
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton

@Composable
internal fun AutoDownloadFavoritesSetting(
    highlightTargetId: String?,
    highlightPulse: Int,
    onHighlightFinished: (() -> Unit)?,
    loadExisting: suspend (Context) -> List<SongItem> = ::loadFavoritesToDownload,
    download: (Context, List<SongItem>) -> Unit = GlobalDownloadManager::startBatchDownload
) {
    val context = LocalContext.current.applicationContext
    var checkExisting by remember { mutableStateOf(false) }
    var existing by remember { mutableStateOf(emptyList<SongItem>()) }

    LaunchedEffect(checkExisting) {
        existing = if (checkExisting) loadExisting(context) else emptyList()
    }

    AutoSettingSpecSwitchItem(
        setting = AutoSettingsSchema.download.autoDownloadFavoritesEnabled,
        highlightTargetId = highlightTargetId,
        highlightPulse = highlightPulse,
        onHighlightFinished = onHighlightFinished,
        afterCheckedChange = { enabled -> checkExisting = enabled }
    )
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
}

@Composable
private fun ExistingFavoritesDialog(count: Int, onDownload: () -> Unit, onSkip: () -> Unit) {
    MiuixSettingsDialog(
        onDismissRequest = onSkip,
        title = { Text(stringResource(CoreCommonR.string.settings_auto_download_favorites_existing_title)) },
        text = {
            Text(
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
    FavoritesPlaylist.firstOrNull(repository.playlists.value, context)?.songs.orEmpty().notDownloaded()
}
