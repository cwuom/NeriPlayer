package moe.ouom.neriplayer.ui.viewmodel.mod

import java.util.concurrent.ConcurrentHashMap
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.hook.ModLists
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreSearchFetchResult
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreSearchResult

/**
 * 真正拿去搜索的文字。模组每次改出来的不一定一样，一次搜索只在第一页问，后面几页接着用，拼起来才是同一次搜索的结果
 */
internal class ModSearchWords(
    private val ask: suspend (source: String, query: String) -> String = { source, query -> AppContainer.mods.lists.query(source, query) }
) {
    private class Asked(val query: String, val words: String)

    private val last = ConcurrentHashMap<String, Asked>()

    suspend fun of(source: String, query: String, page: Int): String {
        val asked = last[source]?.takeIf { page > 1 && it.query == query } ?: Asked(query, ask(source, query)).also { last[source] = it }
        return asked.words
    }
}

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
    return items.mapNotNull { item ->
        if (item !is ExploreSearchResult.Song) item
        else if (remaining.hasNext()) ExploreSearchResult.Song(remaining.next())
        else null
    }
}
