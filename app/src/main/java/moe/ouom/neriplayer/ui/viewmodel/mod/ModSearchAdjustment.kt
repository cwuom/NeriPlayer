package moe.ouom.neriplayer.ui.viewmodel.mod

import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.hook.ModLists
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreSearchFetchResult
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreSearchResult

/** 让订阅了搜索结果的模组过滤或重排歌曲；歌单、歌手等其他条目留在原来的相对位置 */
internal suspend fun ExploreSearchFetchResult.adjustedByMods(
    source: String,
    query: String,
    lists: ModLists = AppContainer.mods.lists
): ExploreSearchFetchResult {
    val original = songs
    val adjusted = lists.search(source, query, original)
    if (adjusted === original) return this
    return copy(items = replaceSongs(items, adjusted))
}

private fun replaceSongs(items: List<ExploreSearchResult>, songs: List<SongItem>): List<ExploreSearchResult> {
    val remaining = songs.iterator()
    val videos = items.filterIsInstance<ExploreSearchResult.Song>().associate { it.song.id to it.biliMeta }
    return items.mapNotNull { item ->
        if (item !is ExploreSearchResult.Song) item
        else if (remaining.hasNext()) remaining.next().let { ExploreSearchResult.Song(it, videos[it.id]) }
        else null
    }
}
