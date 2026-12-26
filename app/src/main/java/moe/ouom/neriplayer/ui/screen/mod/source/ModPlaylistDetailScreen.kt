package moe.ouom.neriplayer.ui.screen.mod.source

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.screen.mod.list.ShownPlaylist
import moe.ouom.neriplayer.ui.screen.mod.place.modSubject
import moe.ouom.neriplayer.ui.screen.mod.source.saved.ModSaveButton
import moe.ouom.neriplayer.ui.screen.server.album.RemoteSongCollection
import moe.ouom.neriplayer.ui.screen.server.album.RemoteSongCollectionScreen
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseRequest
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseViewModel

@Composable
internal fun ModPlaylistDetailScreen(
    opened: ModPlaylist,
    onBack: () -> Unit,
    onSongClick: (List<SongItem>, Int) -> Unit,
    offlineMode: Boolean,
    mods: AppMods = AppContainer.mods,
    seenBy: String? = null
) {
    val key = modPlaylistDetailKey(opened)
    val vm: ModBrowseViewModel = viewModel(key = key)
    val owner = rememberModContentOwner(opened.modId, mods)
    val given = rememberStillOpen(opened, key, mods, seenBy)
    LaunchedEffect(given, owner) { vm.show(ModBrowseRequest.Songs(given), owner) }
    val state = vm.shownTo(owner)
    // 脚本可能随内容补全了标题、封面和简介。用户刚改的名字比它们都新，这一页也还是同一个歌单
    var renamed by remember(given) { mutableStateOf<ModPlaylist?>(null) }
    val playlist = (state.playlist ?: given).let { known -> renamed?.let { known.copy(title = it.title, description = it.description) } ?: known }
    var removing by remember(key) { mutableStateOf<ModSongRemoval?>(null) }
    var deleting by remember(key) { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val target = remember(playlist) { ModTarget.of(playlist) }
    val canRemove = playlist.editable && mods.manager.find(playlist.modId)?.let(mods.playlists.edits::canRemove) == true
    RemoteSongCollectionScreen(
        RemoteSongCollection(
            key = key,
            title = playlist.title,
            subtitle = "",
            coverUrl = playlist.coverUrl,
            songs = state.songs,
            loading = state.loading,
            error = state.error?.asString(),
            onRetry = vm::retry,
            onLoadMore = if (state.hasMore) vm::loadMore else null,
            onRefresh = vm::refresh,
            onRemove = if (canRemove) ({ songs, onAgreed -> removing = ModSongRemoval(songs, onAgreed) }) else null,
            shown = ShownPlaylist(playlist.modId, playlist.id, playlist.title),
            about = modPlaylistAbout(playlist),
            // 换了账号还没听到新的回答时，不知道这个编号现在是哪个歌单，先不能收藏
            actions = { if (playlist.title.isNotEmpty()) ModSaveButton(target, tellPlatform = !playlist.editable) },
            menu = { close ->
                ModPlaylistMenuItems(
                    remember(playlist) { ModPlaylistActions.of(playlist, mods) }, close,
                    onShare = { shareModTarget(context, scope, mods, target) },
                    onRename = { mods.renamePlaylist(playlist) { renamed = it } }, onDelete = { deleting = true }
                )
            },
            subject = playlist.modSubject()
        ),
        onBack, onSongClick, offlineMode
    )
    if (deleting) ModPlaylistDeletionDialog(playlist.title, onDismiss = { deleting = false }) { mods.deletePlaylist(playlist, onBack) }
    removing?.let { removal ->
        ModSongRemovalDialog(playlist.title, removal.songs.size, onDismiss = { removing = null }) {
            removal.onAgreed()
            mods.editPlaylists(playlist.modId) { remove(playlist, removal.songs) }
        }
    }
}

/** 问过用户以后才退出多选，点了取消时选好的歌还在 */
private class ModSongRemoval(val songs: List<SongItem>, val onAgreed: () -> Unit)

@Composable
private fun ModSongRemovalDialog(title: String, count: Int, onDismiss: () -> Unit, onRemove: () -> Unit) = OriginalAppText {
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreCommonR.string.mod_removal_playlist, title, count)) },
        text = { DialogMessage(stringResource(CoreCommonR.string.mod_playlist_remove_note)) },
        confirmButton = {
            MiuixSettingsButton(onClick = {
                onDismiss()
                onRemove()
            }) { Text(stringResource(CoreCommonR.string.mod_removal_confirm)) }
        },
        dismissButton = { MiuixSettingsTextButton(onClick = onDismiss) { Text(stringResource(CoreCommonR.string.action_cancel)) } }
    )
}

internal fun modPlaylistDetailKey(playlist: ModPlaylist): String = "mod-playlist:${playlist.modId}:${playlist.id}"
