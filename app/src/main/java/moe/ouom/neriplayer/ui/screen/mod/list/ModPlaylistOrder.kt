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
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.store.ModAnswerer
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods

/** 用户打开的歌单。[source] 和模组看到的歌曲来源用同样的写法 */
internal class ShownPlaylist(val source: String, val id: String, val title: String)

/** 现在有没有模组要整理歌单。它排过的顺序不是歌单自己的顺序，这时不能再拖动排序 */
@Composable
internal fun modsArrangePlaylists(): Boolean = playlistArranger() != null

/** 让模组整理打开的歌单。先照原样显示，模组答了再换上；没有模组要整理时原样返回 */
@Composable
internal fun rememberModPlaylist(playlist: ShownPlaylist, songs: List<SongItem>): List<SongItem> = rememberArrangedPlaylist(playlist, songs).items

/** 和 [rememberModPlaylist] 一样，还能看出模组是不是已经答完了现在这份 */
@Composable
internal fun rememberArrangedPlaylist(playlist: ShownPlaylist, songs: List<SongItem>): ArrangedList<SongItem> {
    val by = playlistArranger() ?: return ArrangedList(songs, settled = true)
    return rememberArranged(playlist, by, songs) { by.lists.playlist(playlist.source, playlist.id, playlist.title, songs) }
}

/** [settled] 为 false 时模组还没答完，[items] 是原样或者上一次排好的 */
internal class ArrangedList<T>(val items: List<T>, val settled: Boolean)

/** 和 [rememberArrangedPlaylist] 一样，列表里放的不是歌曲对象 */
@Composable
internal fun <T : Any> rememberArrangedPlaylistOf(playlist: ShownPlaylist, items: List<T>, asSong: (T) -> SongItem): ArrangedList<T> {
    val by = playlistArranger() ?: return ArrangedList(items, settled = true)
    return rememberArranged(playlist, by, items) { by.lists.playlistOf(playlist.source, playlist.id, playlist.title, items, asSong) }
}

/** 现在会整理这类列表的模组。换了版本、授权或设置就不相等，之前的答案要重新问 */
@Composable
internal fun rememberAnswering(mods: AppMods, hook: ModHook): List<ModAnswerer> {
    val installed by mods.manager.mods.collectAsStateWithLifecycle()
    return remember(mods, installed) { mods.manager.answering(hook) }
}

private data class Arranger(val lists: ModLists, val mods: List<ModAnswerer>)

@Composable
private fun playlistArranger(): Arranger? {
    val mods = LocalSongMenuMods.current ?: return null
    return rememberAnswering(mods, ModHook.LoadPlaylist).takeIf { it.isNotEmpty() }?.let { Arranger(mods.lists, it) }
}

/** 问模组的一次。和现在要问的不相等时，之前的答案已经过时 */
private data class Question<T>(val title: String, val by: Arranger, val items: List<T>)

private class Arranged<T>(val question: Question<T>, val items: List<T>)

/** 歌单内容变了而模组还没重新答完时，仍显示上一次排好的，不来回闪 */
@Composable
private fun <T : Any> rememberArranged(playlist: ShownPlaylist, by: Arranger, items: List<T>, arrange: suspend () -> List<T>): ArrangedList<T> {
    var arranged by remember(playlist.source, playlist.id) { mutableStateOf<Arranged<T>?>(null) }
    val question = Question(playlist.title, by, items)
    LaunchedEffect(playlist.source, playlist.id, question) {
        arranged = Arranged(question, withContext(Dispatchers.Default) { arrange() })
    }
    val shown = arranged ?: return ArrangedList(items, settled = false)
    return ArrangedList(if (shown.question.items === items || items.isNotEmpty()) shown.items else items, settled = shown.question == question)
}
