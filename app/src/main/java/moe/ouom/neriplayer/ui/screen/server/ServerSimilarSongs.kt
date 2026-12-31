package moe.ouom.neriplayer.ui.screen.server

import android.content.res.Resources
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalResources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.heartbeat.playAllStartIndex
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.subsonicErrorMessageRes
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar

/** 以一首歌、一张专辑或一位歌手为起点播放相似歌曲；服务器没有相似数据时保持当前播放，只给出提示 */
internal class ServerSimilarSongs(
    private val scope: CoroutineScope,
    private val resources: Resources,
    private val load: suspend (profileId: String, id: String, artist: Boolean) -> List<SongItem>,
    private val loadAlbum: suspend (ServerAlbum) -> List<SongItem>,
    private val play: (List<SongItem>) -> Unit,
    private val pending: PendingServerPlayback,
    private val showMessage: suspend (String) -> Unit
) {
    fun play(song: SongItem) {
        val ref = ServerSongRef.from(song) ?: return
        start(ref.toString(), song) { load(ref.profileId, ref.songId, false) }
    }

    fun play(artist: ServerArtist) = start(artist.id, null) { load(artist.profileId, artist.id, true) }

    fun play(album: ServerAlbum) = start(album.id, null) { loadAlbum(album) }

    private fun start(from: String, first: SongItem?, load: suspend () -> List<SongItem>) {
        pending.start {
            val similar = try { load() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                NPLogger.w("ServerSimilarSongs", "Load similar songs failed: from=$from", error)
                notify(subsonicErrorMessageRes(error))
                return@start
            }
            val songs = (listOfNotNull(first) + similar).distinctBy { it.stableKey() }
            // 没有外部数据时，服务器可能只拿起点那首歌本身来凑数
            if (songs.size <= (if (first == null) 0 else 1)) notify(CoreCommonR.string.server_similar_empty)
            else play(songs)
        }
    }

    private fun notify(message: Int) {
        scope.launch { showMessage(resources.getString(message)) }
    }
}

@Composable
internal fun rememberServerSimilarSongs(snackbar: SnackbarHostState): ServerSimilarSongs {
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    return remember(scope, resources, snackbar) {
        ServerSimilarSongs(
            scope, resources,
            load = { profileId, id, artist -> AppContainer.subsonicRepository.similarSongs(profileId, id, artist) },
            loadAlbum = { AppContainer.subsonicRepository.similarSongs(it) },
            play = { songs -> PlayerManager.playPlaylist(songs, playAllStartIndex(songs, shuffled = false)) },
            pending = PendingServerPlayback.shared,
            showMessage = { snackbar.showNeriSnackbar(it) }
        )
    }
}
