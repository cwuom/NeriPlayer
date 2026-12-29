package moe.ouom.neriplayer.data.local.playlist

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryHint
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.together.RoomSongs

/**
 * 共用的收藏同步眼里的本地歌单，只有「我喜欢的音乐」里来自音乐服务器的歌。
 *
 * [described] 给要加进来的歌配上专辑和歌手的链接，[changed] 让界面上的红心跟着变
 */
class LocalPlaylistRepository internal constructor(
    private val library: LibraryStore,
    private val described: suspend (List<SongItem>) -> List<Song>,
    private val changed: suspend () -> Unit
) {
    private val state = MutableStateFlow<List<LocalPlaylist>>(emptyList())
    private val reading = Mutex()

    internal val playlists: StateFlow<List<LocalPlaylist>> = state.asStateFlow()

    /** 曲库变了就重新读一次。先读到的不能盖掉后读到的，所以一个个来 */
    internal suspend fun reload() = reading.withLock {
        val songs = library.playlistSongs(FavoritesPlaylist.SYSTEM_ID).filter { it.platform == Platform.SUBSONIC && !it.isStation }
        state.value = listOf(LocalPlaylist(FavoritesPlaylist.SYSTEM_ID, "", songs.mapTo(mutableListOf(), RoomSongs::convert), modifiedAt = 0))
    }

    /** 关着的时候不跟着曲库变，手上这份就旧了，下次要用时重新读 */
    internal suspend fun forget() = reading.withLock { state.value = emptyList() }

    internal suspend fun awaitInitialized(): Boolean {
        if (state.value.isEmpty()) reload()
        return true
    }

    internal suspend fun addSongsToPlaylist(playlistId: Long, songs: List<SongItem>) {
        val added = described(songs)
        change { library.addToPlaylist(playlistId, added, fromSync = it) }
    }

    internal suspend fun removeSongsFromPlaylistByIdentity(playlistId: Long, songs: List<SongItem>) =
        change { library.removeFromPlaylist(playlistId, songs.map { song -> RoomSongs.toSong(song).key }, fromSync = it) }

    /** 改完要等新的列表读好，接着做的事才看得到。动手之后被取消也要做完，不然曲库改了，界面上的红心却没变 */
    private suspend fun change(write: suspend (fromSync: Boolean) -> Unit) {
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            write(currentCoroutineContext()[LocalPlaylistHistoryHint]?.fromSync == true)
            reload()
            changed()
        }
    }
}
