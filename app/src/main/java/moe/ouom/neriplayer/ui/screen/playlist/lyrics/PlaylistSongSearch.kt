package moe.ouom.neriplayer.ui.screen.playlist.lyrics

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.lyrics.LyricHit
import moe.ouom.neriplayer.data.local.lyrics.LyricLibrary
import moe.ouom.neriplayer.data.local.lyrics.LyricLibrarySong
import moe.ouom.neriplayer.data.local.lyrics.neteaseLyricId
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.region.rememberLocalOnlySetting
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernListItemSurface
import moe.ouom.neriplayer.ui.screen.playlist.playlistModernListSecondaryContentColor
import moe.ouom.neriplayer.ui.screen.playlist.playlistReadableAccentColor
import moe.ouom.neriplayer.ui.screen.playlist.rememberPlaylistSearchContext
import moe.ouom.neriplayer.ui.screen.playlist.rememberPlaylistSearchResultsOrNull
import moe.ouom.neriplayer.ui.screen.playlist.shouldBuildPlaylistSearchIndex
import moe.ouom.neriplayer.ui.screen.tab.library.lyrics.LyricHitReason
import moe.ouom.neriplayer.ui.screen.tab.library.lyrics.LyricSearchLook
import moe.ouom.neriplayer.ui.screen.tab.library.lyrics.LyricSearchSources
import moe.ouom.neriplayer.ui.screen.tab.library.lyrics.LyricSearchStatus
import moe.ouom.neriplayer.ui.screen.tab.library.lyrics.LyricSearchView
import moe.ouom.neriplayer.ui.screen.tab.library.lyrics.rememberLyricSearch
import moe.ouom.neriplayer.util.search.playlistSearchValues

/**
 * 歌单里的搜索结果：歌名、歌手对上的在前，靠歌词或译名才对上的接在后面
 *
 * 两种结果放在同一个列表里，播放、菜单和多选不用分开处理
 */
@Stable
internal class PlaylistSongSearch<T>(
    val items: List<T>,
    val lyrics: LyricSearchView,
    val askOnline: () -> Unit,
    private val foundByLyric: Map<String, LyricHit>,
    private val located: LocatedLyric?
) {
    /** 这一页是从媒体库的歌词结果跳过来的 */
    val locating: Boolean get() = located != null

    /** 不会再有结果了，可以显示“没有匹配” */
    val foundNothing: Boolean get() = items.isEmpty() && lyrics.foundNothing

    /** 要写在这一行里的歌词或译名：靠它们才搜到的歌，或者从媒体库的歌词结果跳过来的那首 */
    fun lyricOf(song: SongItem): LyricHit? {
        val target = located?.takeIf { it.row != null }
        if (foundByLyric.isEmpty() && target == null) return null
        val key = song.stableKey()
        return foundByLyric[key] ?: target?.takeIf { it.row == key }?.hit
    }
}

/** 从媒体库的歌词结果跳过来要找的歌，[row] 是在这个歌单里认出来的那一行 */
@Stable
internal class LocatedLyric(val hit: LyricHit) {
    var row by mutableStateOf<String?>(null)
    var reached = false
}

/** 从歌词结果跳过来时要定位的歌，每次打开只取一次 */
@Composable
internal fun rememberLocatedLyric(source: String, id: Long): LocatedLyric? {
    val locator = LocalLyricLocator.current
    return remember(locator, source, id) { locator.take(source, id)?.let(::LocatedLyric) }
}

@Composable
internal fun rememberPlaylistSongSearch(
    query: String,
    songs: List<SongItem>,
    searchVisible: Boolean,
    offlineMode: Boolean,
    located: LocatedLyric? = null,
    complete: Boolean = true
): PlaylistSongSearch<SongItem> {
    val context = rememberPlaylistSearchContext()
    return rememberPlaylistSongSearch(
        query, songs, searchVisible, offlineMode, located, complete,
        songOf = { it }, tokens = { it.playlistSearchValues(context) }
    )
}

/** [complete] 为 false 时歌单还没读全，没搜到不代表真的没有，不会自己联网 */
@Composable
internal fun <T> rememberPlaylistSongSearch(
    query: String,
    latest: List<T>,
    searchVisible: Boolean,
    offlineMode: Boolean,
    located: LocatedLyric?,
    complete: Boolean,
    songOf: (T) -> SongItem,
    tokens: (T) -> Iterable<Any?>,
    extra: Any? = null
): PlaylistSongSearch<T> {
    // 刷新回来内容没变时也会换一批新对象。按歌名搜的和按歌词搜的要用同一批，不然认不出是同一行，会列两次
    val items = remember(latest, extra) { latest }
    val named = if (shouldBuildPlaylistSearchIndex(searchVisible, query)) {
        rememberPlaylistSearchResultsOrNull(query, items, tokens, extra)
    } else {
        items
    }
    val words = query.trim()
    val online = !offlineMode && !rememberLocalOnlySetting()
    val source = remember(items, extra, complete) { PlaylistLyricSource(items, complete, songOf) }
    val sources = remember(source, online) { source.searchSources(online) }
    val search = rememberLyricSearch(words, sources, online, otherMatches = named?.isNotEmpty())
    if (words.isEmpty()) {
        return PlaylistSongSearch(items, LyricSearchView(), search::askOnline, emptyMap(), located)
    }
    val view = search.view
    val rows = source.rows
    return remember(named, view, rows, located) {
        val byName = named.orEmpty()
        val byLyric = rows?.foundBy(view.hits, except = byName).orEmpty()
        PlaylistSongSearch(
            items = if (byLyric.isEmpty()) byName else byName + byLyric.map { it.item },
            lyrics = view,
            askOnline = search::askOnline,
            foundByLyric = byLyric.associate { it.key to it.hit },
            located = located
        )
    }
}

/** 列表里有要定位的那首歌后滚过去，歌单可能要等一会儿才读出来。[listIndexOf] 把歌的序号换成列表里的位置 */
@Composable
internal fun <T> ScrollToLocatedLyric(
    located: LocatedLyric?,
    items: List<T>,
    listState: LazyListState,
    songOf: (T) -> SongItem,
    listIndexOf: (Int) -> Int
) {
    if (located == null) return
    LaunchedEffect(located, items) {
        if (located.reached || items.isEmpty()) return@LaunchedEffect
        val index = withContext(Dispatchers.Default) { items.indexOfHit(located.hit, songOf) }
        if (index < 0) return@LaunchedEffect
        located.row = songOf(items[index]).stableKey()
        listState.scrollToItem(listIndexOf(index))
        located.reached = true
    }
}

/** 先认同一首，再认网易云编号，最后看歌名和歌手：下载过的歌和在线的那首是两首，歌名也可能改过 */
internal fun <T> List<T>.indexOfHit(hit: LyricHit, songOf: (T) -> SongItem): Int {
    val key = hit.song.stableKey()
    val exact = indexOfFirst { songOf(it).stableKey() == key }
    if (exact >= 0) return exact
    val online = hit.song.neteaseLyricId()?.let { id -> indexOfFirst { songOf(it).neteaseLyricId() == id } } ?: -1
    if (online >= 0) return online
    val title = hit.song.shownTitle()
    return indexOfFirst { songOf(it).shownTitle() == title }
}

/** 歌单里的歌词结果写在歌名和歌手下面 */
@Composable
internal fun PlaylistRowLyric(hit: LyricHit?) {
    if (hit != null) LyricHitReason(hit, playlistLyricLook(), MaterialTheme.typography.bodySmall)
}

/** 歌词搜索的进度，跟在搜到的歌后面 */
internal fun LazyListScope.playlistLyricStatus(search: PlaylistSongSearch<*>, coverUrl: String?, offlineMode: Boolean) {
    if (!search.lyrics.hasStatus) return
    item(key = "playlist_lyric_status", contentType = "playlist_lyric_status") {
        PlaylistModernListItemSurface(coverUrl, offlineMode) {
            LyricSearchStatus(search.lyrics, playlistLyricLook(), search.askOnline)
        }
    }
}

@Composable
private fun playlistLyricLook() = LyricSearchLook(
    accent = playlistReadableAccentColor(),
    plain = playlistModernListSecondaryContentColor(),
    notice = playlistReadableAccentColor(),
    elsewhere = AppR.string.library_lyric_elsewhere_playlist,
    noMore = AppR.string.library_lyric_no_more_playlist
)

private fun SongItem.shownTitle() = displayName() to displayArtist()

/** 一个歌单的歌词搜索用到的歌，第一次真的要搜时才整理 */
private class PlaylistLyricSource<T>(
    private val items: List<T>,
    private val complete: Boolean,
    private val songOf: (T) -> SongItem
) {
    private var library: LyricLibrary? = null

    var rows by mutableStateOf<PlaylistLyricRows<T>?>(null)
        private set

    private suspend fun library(): LyricLibrary {
        library?.let { return it }
        val (built, builtRows) = withContext(Dispatchers.Default) {
            val songs = items.map { item -> ensureActive(); songOf(item) }
            val library = LyricLibrary(songs.asSequence().map { LyricLibrarySong(it) }, complete, onlyThese = true)
            library to PlaylistLyricRows(items, songs.map { it.stableKey() })
        }
        library = built
        rows = builtRows
        return built
    }

    fun searchSources(online: Boolean): LyricSearchSources {
        val lyrics by lazy { AppContainer.libraryLyrics }
        return LyricSearchSources(
            cached = { key -> flow { emitAll(lyrics.cached.search(library(), key)) } },
            online = if (online) { words, key -> lyrics.online.search(library(), words, key) } else null,
            everyVersion = true
        )
    }
}

internal class PlaylistLyricRow<T>(val item: T, val key: String, val hit: LyricHit)

/** 歌单里每一行的编号。提前在后台算好，结果出来时不用在界面线程上算几千首 */
internal class PlaylistLyricRows<T>(private val items: List<T>, private val keys: List<String>) {
    /** [hits] 对应的行，先搜到的在前，联网多找到的只会接在后面；[except] 是已经按歌名搜到的 */
    fun foundBy(hits: List<LyricHit>, except: List<T>): List<PlaylistLyricRow<T>> {
        if (hits.isEmpty()) return emptyList()
        val wanted = hits.withIndex().associateBy { (_, hit) -> hit.song.stableKey() }
        // 按是不是同一个对象比，歌很多时逐个字段比较太慢
        val shown: MutableSet<Any?> = Collections.newSetFromMap(IdentityHashMap(except.size))
        shown.addAll(except)
        return items.indices.mapNotNull { index ->
            val (order, hit) = wanted[keys[index]] ?: return@mapNotNull null
            if (items[index] in shown) null else order to PlaylistLyricRow(items[index], keys[index], hit)
        }.sortedBy { it.first }.map { it.second }
    }
}
