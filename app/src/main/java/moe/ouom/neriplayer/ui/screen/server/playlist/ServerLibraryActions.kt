package moe.ouom.neriplayer.ui.screen.server.playlist

import android.content.res.Resources
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalResources
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.playlist.launchLocalPlaylistMutation
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.subsonic.api.subsonicErrorMessageRes
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicLibraryEditor
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar

/** 执行服务器歌单和收藏的改动并提示结果；点过之后离开页面也会做完，只是不再提示 */
internal class ServerLibraryActions(
    private val scope: CoroutineScope,
    private val resources: Resources,
    private val editor: SubsonicLibraryEditor,
    private val showMessage: suspend (String) -> Unit
) {
    fun create(profileId: String, name: String, songs: List<SongItem> = emptyList(), onDone: () -> Unit = {}) =
        run("createServerPlaylist", { resources.getString(CoreCommonR.string.server_playlist_saved) }, onDone) {
            editor.createPlaylist(profileId, name, songs)
        }

    fun add(playlist: ServerAlbum, songs: List<SongItem>, onDone: () -> Unit = {}) = run("addToServerPlaylist", { added ->
        resources.getString(
            if (added > 0) CoreCommonR.string.server_playlist_added else CoreCommonR.string.server_playlist_already_added,
            playlist.name
        )
    }, onDone) { editor.addToPlaylist(playlist, songs) }

    fun remove(playlist: ServerAlbum, songs: List<SongItem>) =
        run("removeFromServerPlaylist", { resources.getString(CoreCommonR.string.server_playlist_removed) }) {
            editor.removeFromPlaylist(playlist, songs)
        }

    fun rename(playlist: ServerAlbum, name: String, onDone: () -> Unit) =
        run("renameServerPlaylist", { resources.getString(CoreCommonR.string.server_playlist_saved) }, onDone) {
            editor.renamePlaylist(playlist, name)
        }

    fun setPublic(playlist: ServerAlbum, public: Boolean, onDone: () -> Unit) =
        run("setServerPlaylistPublic", { resources.getString(CoreCommonR.string.server_playlist_saved) }, onDone) {
            editor.setPlaylistPublic(playlist, public)
        }

    fun delete(playlist: ServerAlbum, onDone: () -> Unit) =
        run("deleteServerPlaylist", { resources.getString(CoreCommonR.string.server_playlist_saved) }, onDone) {
            editor.deletePlaylist(playlist)
        }

    fun star(album: ServerAlbum, starred: Boolean, onResult: (saved: Boolean) -> Unit) =
        run("starServerAlbum", { starMessage(starred) }, { onResult(true) }, { onResult(false) }) { editor.setStarred(album, starred) }

    fun star(artist: ServerArtist, starred: Boolean, onResult: (saved: Boolean) -> Unit) =
        run("starServerArtist", { starMessage(starred) }, { onResult(true) }, { onResult(false) }) { editor.setStarred(artist, starred) }

    private fun starMessage(starred: Boolean) =
        resources.getString(if (starred) CoreCommonR.string.favorite_added else CoreCommonR.string.favorite_removed)

    private fun <T> run(operation: String, success: (T) -> String, onDone: () -> Unit = {}, onFailed: () -> Unit = {},
                        mutation: suspend () -> T) {
        scope.launchLocalPlaylistMutation(operation = operation, onResult = { result ->
            val message = result.fold(success) { resources.getString(subsonicErrorMessageRes(it)) }
            // 页面已经关掉时，它的返回操作会作用到用户后来打开的页面上
            if (scope.isActive) { if (result.isSuccess) onDone() else onFailed() }
            scope.launch { showMessage(message) }
        }, mutation = mutation)
    }
}

@Composable
internal fun rememberServerLibraryActions(snackbar: SnackbarHostState): ServerLibraryActions {
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    return remember(scope, resources, snackbar) {
        ServerLibraryActions(scope, resources, AppContainer.subsonicRepository.editor) { snackbar.showNeriSnackbar(it) }
    }
}
