package moe.ouom.neriplayer.ui.screen.mod.list

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.hook.ModLists
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods

/** 用户打开的歌单。[source] 和模组看到的歌曲来源用同样的写法 */
internal class ShownPlaylist(val source: String, val id: String, val title: String)

/** 现在有没有模组要整理歌单。它排过的顺序不是歌单自己的顺序，这时不能再拖动排序 */
@Composable
internal fun modsArrangePlaylists(): Boolean = playlistArranger() != null

/** 让模组整理打开的歌单。先照原样显示，模组答了再换上；没有模组要整理时原样返回 */
@Composable
internal fun rememberModPlaylist(playlist: ShownPlaylist, songs: List<SongItem>): List<SongItem> {
    val lists = playlistArranger() ?: return songs
    return rememberArranged(playlist, songs) { lists.playlist(playlist.source, playlist.id, playlist.title, songs) }
}

/** 列表里放的不是歌曲对象的歌单 */
@Composable
internal fun <T : Any> rememberModPlaylistOf(playlist: ShownPlaylist, items: List<T>, asSong: (T) -> SongItem): List<T> {
    val lists = playlistArranger() ?: return items
    return rememberArranged(playlist, items) { lists.playlistOf(playlist.source, playlist.id, playlist.title, items, asSong) }
}

@Composable
private fun playlistArranger(): ModLists? {
    val mods = LocalSongMenuMods.current ?: return null
    val installed by mods.manager.mods.collectAsStateWithLifecycle()
    return remember(mods, installed) { mods.lists.takeIf(ModLists::changesPlaylists) }
}

private class Arranged<T>(val from: List<T>, val items: List<T>)

/** 歌单内容变了而模组还没重新答完时，仍显示上一次排好的，不来回闪 */
@Composable
private fun <T : Any> rememberArranged(playlist: ShownPlaylist, items: List<T>, arrange: suspend () -> List<T>): List<T> {
    var arranged by remember(playlist.source, playlist.id) { mutableStateOf<Arranged<T>?>(null) }
    LaunchedEffect(playlist.source, playlist.id, items) {
        arranged = Arranged(items, withContext(Dispatchers.Default) { arrange() })
    }
    val shown = arranged ?: return items
    return if (shown.from === items || items.isNotEmpty()) shown.items else items
}
