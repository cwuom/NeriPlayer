package moe.ouom.neriplayer.kmp.library

import java.text.Normalizer
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.search.SearchTextMatcher
import moe.ouom.neriplayer.common.search.SearchTextQuery
import moe.ouom.neriplayer.common.search.SongSearchBias
import moe.ouom.neriplayer.kmp.model.Song

/**
 * 搜歌时比对的文字和轻重，与安卓的 `playlistSearchValues` 一致。[original] 是改名之前的样子，按原来的名字也要找得到。
 *
 * 平台编号不放进来：编号里什么数字字母都有，搜“19”会带出一大片不相干的歌，由 [SongIndex] 整个比对
 */
internal fun Song.searchValues(original: Song = this): List<SearchTextMatcher.Value> = buildList {
    add(SearchTextMatcher.value(title, SongSearchBias.TITLE))
    add(SearchTextMatcher.value(subtitle, SongSearchBias.TITLE_VARIANT))
    add(SearchTextMatcher.value(artist, SongSearchBias.ARTIST))
    for (singer in artists) if (singer.name != artist) add(SearchTextMatcher.value(singer.name, SongSearchBias.ARTIST))
    add(SearchTextMatcher.value(album, SongSearchBias.ALBUM))
    if (original.title != title) add(SearchTextMatcher.value(original.title, SongSearchBias.TITLE_VARIANT))
    if (original.artist != artist) add(SearchTextMatcher.value(original.artist, SongSearchBias.ARTIST_VARIANT))
    relativePath?.let { path ->
        add(SearchTextMatcher.value(path.substringAfterLast('/'), SongSearchBias.FILE_NAME))
        if ('/' in path) add(SearchTextMatcher.value(path, SongSearchBias.FILE_PATH))
    }
}

/** 标点不参与比对，只打了标点时什么都算对得上，这时要按原样找。什么都没打不算，那是要看全部 */
private fun String.isOnlyPunctuation(): Boolean = isNotBlank() && none(Char::isLetterOrDigit)

/** 一张列表的搜索表：拼音只在建表时算一遍，之后每打一个字只是查表。列表换了就要重新建 */
class SongIndex internal constructor(private val songs: List<Song>, original: (Song) -> Song) {
    private val values = songs.map { it.searchValues(original(it)) }
    private val texts = SearchTextMatcher.index(songs.indices.toList(), values::get)

    /** 找到的是第几首，越像的越靠前，一样像的不改先后 */
    @Throws(CancellationException::class)
    suspend fun find(query: String): List<Int> = withContext(Dispatchers.Default) { places(query.trim()) }

    private fun places(query: String): List<Int> {
        if (query.isOnlyPunctuation()) return songs.indices.filter { at -> values[at].any { query in it.raw?.toString().orEmpty() } }
        val exact = songs.indices.filter { songs[it].id.equals(query, ignoreCase = true) }
        return (exact + texts.filterAndRank(query)).distinct()
    }
}

/** 设置项、名单这类不多的条目，每一行的几段文字越靠前越要紧。返回找到的是第几行，越像的越靠前 */
fun rankRows(query: String, rows: List<List<String>>): List<Int> {
    if (query.isOnlyPunctuation()) return rows.indices.filter { row -> rows[row].any { query.trim() in it } }
    return SearchTextMatcher.filterAndRank(query, rows.indices.toList()) { row ->
        rows[row].mapIndexed { place, text -> SearchTextMatcher.value(text, place * SongSearchBias.ARTIST) }
    }
}

/** 只筛选、不改先后的列表用：空格隔开的每个词都要在某一段文字里，不分大小写和音调，中文也认全拼和首字母 */
class TextFilter(query: String) {
    private class Word(text: String) {
        private val folded = text.folded()
        private val spelled = SearchTextQuery(text)
        fun isIn(text: String) = folded in text.folded() || spelled.matches(text)
    }

    private val words = query.split(' ', '\u3000').filter { it.isNotBlank() }.map(::Word)

    fun matches(texts: List<String>): Boolean = words.all { word -> texts.any(word::isIn) }
}

private fun String.folded(): String =
    Normalizer.normalize(this, Normalizer.Form.NFKD).filterNot { it.category == CharCategory.NON_SPACING_MARK }.lowercase()

/** 歌手、专辑、歌单这样的一组歌：[names] 是看得见的名字，[songs] 是里面的歌，一行一个 */
class SearchGroup(val names: List<String>, val songs: String)

/** 返回找到的是第几组。名字对得上的在前，只是里面有歌对得上的跟在后面，两边都不改先后 */
@Throws(CancellationException::class)
suspend fun filterGroups(query: String, groups: List<SearchGroup>): List<Int> = withContext(Dispatchers.Default) {
    val filter = TextFilter(query)
    val (named, others) = groups.indices.partition { filter.matches(groups[it].names) }
    named + others.filter { filter.matches(groups[it].names + groups[it].songs.split('\n')) }
}
