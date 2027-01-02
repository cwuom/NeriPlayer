package moe.ouom.neriplayer.ui.screen.tab.library.lyrics

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.history.toSongItem
import moe.ouom.neriplayer.data.local.lyrics.LyricLibrary
import moe.ouom.neriplayer.data.local.lyrics.LyricLibrarySong
import moe.ouom.neriplayer.data.local.lyrics.LyricPlace
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.SystemLocalPlaylists
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.history.PlayedEntry
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.platform.youtube.settings.YouTubeContentPreferences
import moe.ouom.neriplayer.platform.youtube.settings.YouTubeContentSettings
import moe.ouom.neriplayer.platform.youtube.settings.visiblePlaylistSongs
import moe.ouom.neriplayer.ui.animation.LocalPageOnScreen
import moe.ouom.neriplayer.ui.region.rememberLocalOnlySetting

/**
 * 播放歌词搜索结果的回调，由导航宿主提供。
 * 媒体库页面的参数表已经很长，不再为它逐层传一个参数；拿不到回调时不搜歌词。
 */
internal val LocalPlayLyricHits = compositionLocalOf<((List<SongItem>, Int) -> Unit)?> { null }

/**
 * [typedHere] 表示搜索词是在这一页输入的，从别的分类带过来的不自动联网；
 * [otherMatches] 是歌单搜索的结果，还没搜完时为空
 */
@Composable
internal fun rememberLibraryLyricSearch(
    playlists: List<LocalPlaylist>,
    query: String,
    offlineMode: Boolean,
    typedHere: Boolean,
    otherMatches: Boolean?
): LibraryLyricSearch {
    val words = if (LocalPlayLyricHits.current == null) "" else query.trim()
    val online = !offlineMode && !rememberLocalOnlySetting()
    val context = LocalContext.current
    val songs = remember(playlists, words.isEmpty()) { LyricLibrarySource(context.applicationContext, playlists) }
    val sources = remember(songs, online, typedHere) { songs.searchSources(online, typedHere) }
    return rememberLyricSearch(words, sources, online, otherMatches)
}

/** 搜 [words] 对上的歌词，为空时不搜。[otherMatches] 是同时按名字搜的结果有没有，还没搜完时为空 */
@Composable
internal fun rememberLyricSearch(
    words: String,
    sources: LyricSearchSources,
    online: Boolean,
    otherMatches: Boolean?
): LibraryLyricSearch {
    val search = remember { LibraryLyricSearch() }
    val latestOtherMatches = rememberUpdatedState(otherMatches)
    SideEffect { search.online = online }
    // 切走的页面还留在组合里，看不见时不能继续搜，更不能过一会儿自己联网
    val onScreen = LocalPageOnScreen.current
    LaunchedEffect(sources, words, onScreen) {
        when {
            words.isEmpty() -> search.clear()
            onScreen -> search.search(words, sources) { snapshotFlow { latestOtherMatches.value }.filterNotNull().first() }
        }
    }
    return search
}

/** 整理歌曲时用到的各个列表。[complete] 为 false 时有的没读出来，会缺歌 */
private class LyricSongLists(
    val favorites: List<FavoritePlaylist>,
    val downloads: List<SongItem>,
    val history: List<PlayedEntry>,
    val content: YouTubeContentPreferences,
    val complete: Boolean
) {
    /** 只比是不是同一份，不逐首比较 */
    fun isSame(other: LyricSongLists): Boolean = favorites === other.favorites && downloads === other.downloads &&
        history === other.history && content == other.content && complete == other.complete
}

/** 搜索框里有字时才整理歌曲，清空后就丢掉。接着输入时用同一次整理，收藏、下载或播放记录变过才重来 */
private class LyricLibrarySource(private val context: Context, private val playlists: List<LocalPlaylist>) : RememberObserver {
    private val scope = CoroutineScope(Dispatchers.Default)
    private var lists: LyricSongLists? = null
    private var build: Deferred<LyricLibrary>? = null

    private suspend fun library(): LyricLibrary {
        val latest = withContext(Dispatchers.Default) { readLists() }
        val current = build?.takeIf { lists?.isSame(latest) == true } ?: startBuild(latest).also {
            build?.cancel()
            build = it
            lists = latest
        }
        return current.await()
    }

    private suspend fun readLists(): LyricSongLists {
        val favorites = FavoritePlaylistRepository.getInstance(context)
        val history = AppContainer.playHistoryRepo
        // 刚启动时这两样可能还没读出来
        val loaded = favorites.awaitInitialized() and history.awaitHistoryLoaded()
        return LyricSongLists(
            favorites = favorites.favorites.value,
            downloads = AppContainer.downloadedLibrarySongs.value,
            history = history.historyFlow.value,
            content = YouTubeContentSettings.preferences.value,
            complete = loaded && GlobalDownloadManager.downloadedSongCatalogReady.value
        )
    }

    private fun startBuild(lists: LyricSongLists): Deferred<LyricLibrary> = scope.async {
        val songs = lyricLibrarySongs(
            context, playlists, lists.favorites, lists.downloads, lists.history, lists.content::visiblePlaylistSongs
        )
        LyricLibrary(songs.onEach { ensureActive() }, lists.complete)
    }

    fun searchSources(online: Boolean, asksItself: Boolean): LyricSearchSources {
        val lyrics by lazy { AppContainer.libraryLyrics }
        return LyricSearchSources(
            cached = { key -> flow { emitAll(lyrics.cached.search(library(), key)) } },
            online = if (online) { words, key -> lyrics.online.search(library(), words, key) } else null,
            asksItself = asksItself
        )
    }

    override fun onRemembered() = Unit

    override fun onForgotten() = scope.cancel()

    override fun onAbandoned() = scope.cancel()
}

/**
 * 先给出的歌单写在结果里，所以用户自己建的歌单排在最前，播放历史排在最后
 *
 * 能从结果里打开的歌单要写明来源和编号。“本地音乐”的页面只列出下载过的歌，所以下载的歌指向它，它自己存的歌只写名字
 *
 * [visible] 去掉用户设置了不看的歌；[playlists] 是页面上显示的那些，已经去掉过
 */
internal fun lyricLibrarySongs(
    context: Context,
    playlists: List<LocalPlaylist>,
    favorites: List<FavoritePlaylist>,
    downloads: List<SongItem>,
    history: List<PlayedEntry>,
    visible: (List<SongItem>) -> List<SongItem> = { it }
): Sequence<LyricLibrarySong> = sequence {
    playlists.forEach { playlist ->
        val name = SystemLocalPlaylists.displayName(playlist.id, playlist.name, context) ?: playlist.name
        val place = if (LocalFilesPlaylist.isSystemPlaylist(playlist, context)) LyricPlace(name) else LyricPlace(name, LyricPlace.LOCAL, playlist.id)
        yieldAll(playlist.songs.toList().map { LyricLibrarySong(it, place) })
    }
    favorites.filterNot { it.isDeleted }.forEach { favorite ->
        val place = if (favorite.hasLyricPlacePage) LyricPlace(favorite.name, favorite.source, favorite.id) else LyricPlace(favorite.name)
        yieldAll(visible(favorite.songs).map { LyricLibrarySong(it, place) })
    }
    val downloaded = LyricPlace(context.getString(CoreCommonR.string.downloaded_songs), LyricPlace.LOCAL, LocalFilesPlaylist.SYSTEM_ID)
    yieldAll(visible(downloads).map { LyricLibrarySong(it, downloaded) })
    val recent = LyricPlace(context.getString(CoreCommonR.string.library_recent_played))
    yieldAll(visible(history.map { it.toSongItem() }).map { LyricLibrarySong(it, recent) })
}
