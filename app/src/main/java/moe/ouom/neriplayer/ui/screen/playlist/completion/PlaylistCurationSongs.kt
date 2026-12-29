package moe.ouom.neriplayer.ui.screen.playlist.completion

import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.isExternalCatalogSong

/** 本地歌曲改文件，在线歌曲改应用里保存的信息，是两件事 */
internal enum class PlaylistCurationKind { LOCAL_FILES, ONLINE_SONGS }

internal class PlaylistCurationSongs(songs: List<SongItem>) {
    val local: List<SongItem> by lazy(LazyThreadSafetyMode.NONE) { songs.filter { it.isLocalSong() } }
    val online: List<SongItem> by lazy(LazyThreadSafetyMode.NONE) { songs.completable() }

    /** 多选时每勾一首都要问一次，找到第一首能处理的就够了，不用把选中的几千首都分好 */
    val isEmpty: Boolean = songs.none { it.isLocalSong() || !it.isExternalCatalogSong() }

    /** 两种都有时为空，要问用户处理哪一种 */
    val onlyKind: PlaylistCurationKind?
        get() = when {
            online.isEmpty() -> PlaylistCurationKind.LOCAL_FILES
            local.isEmpty() -> PlaylistCurationKind.ONLINE_SONGS
            else -> null
        }
}
