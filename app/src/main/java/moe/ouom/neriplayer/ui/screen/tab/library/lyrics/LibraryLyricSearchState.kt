package moe.ouom.neriplayer.ui.screen.tab.library.lyrics

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.history.toSongItem
import moe.ouom.neriplayer.data.local.lyrics.LyricLibrary
import moe.ouom.neriplayer.data.local.lyrics.LyricLibrarySong
import moe.ouom.neriplayer.data.local.playlist.system.SystemLocalPlaylists
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.history.PlayedEntry
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.platform.youtube.settings.YouTubeContentSettings
import moe.ouom.neriplayer.platform.youtube.settings.visiblePlaylistSongs
import moe.ouom.neriplayer.ui.region.rememberLocalOnlySetting

/**
 * 播放歌词搜索结果的回调，由导航宿主提供。
 * 媒体库页面的参数表已经很长，不再为它逐层传一个参数；拿不到回调时不搜歌词。
 */
internal val LocalPlayLyricHits = compositionLocalOf<((List<SongItem>, Int) -> Unit)?> { null }

/** [otherMatches] 是歌单搜索的结果：还没搜完时为空 */
@Composable
internal fun rememberLibraryLyricSearch(
    playlists: List<LocalPlaylist>,
    query: String,
    offlineMode: Boolean,
    otherMatches: Boolean?
): LibraryLyricSearch {
    val search = remember { LibraryLyricSearch() }
    val words = if (LocalPlayLyricHits.current == null) "" else query.trim()
    val online = !offlineMode && !rememberLocalOnlySetting()
    val context = LocalContext.current
    val latestOtherMatches = rememberUpdatedState(otherMatches)
    val songs = remember(playlists, words.isEmpty()) { LyricLibrarySource(context, playlists) }
    LaunchedEffect(songs, words, online) {
        if (words.isEmpty()) return@LaunchedEffect search.clear()
        val lyrics = AppContainer.libraryLyrics
        search.search(
            words,
            LyricSearchSources(
                cached = { key -> flow { emitAll(lyrics.cached.search(songs.library(), key)) } },
                online = if (online) { text, key -> lyrics.online.search(songs.library(), text, key) } else null
            ),
            otherMatches = { snapshotFlow { latestOtherMatches.value }.filterNotNull().first() }
        )
    }
    return search
}

/** 搜索框里有字时才整理歌曲，清空后就丢掉；连续输入时只整理一次 */
private class LyricLibrarySource(private val context: Context, private val playlists: List<LocalPlaylist>) {
    private var built: LyricLibrary? = null

    suspend fun library(): LyricLibrary = built ?: withContext(Dispatchers.Default) {
        lyricLibraryOf(
            context,
            playlists,
            favorites = FavoritePlaylistRepository.getInstance(context).favorites.value,
            downloads = AppContainer.downloadedLibrarySongs.value,
            history = AppContainer.playHistoryRepo.historyFlow.value,
            visible = YouTubeContentSettings.preferences.value::visiblePlaylistSongs
        )
    }.also { built = it }
}

/**
 * 先给出的歌单写在结果里，所以用户自己建的歌单排在最前，播放历史排在最后
 *
 * [visible] 去掉用户设置了不看的歌；[playlists] 是页面上显示的那些，已经去掉过
 */
internal fun lyricLibraryOf(
    context: Context,
    playlists: List<LocalPlaylist>,
    favorites: List<FavoritePlaylist>,
    downloads: List<SongItem>,
    history: List<PlayedEntry>,
    visible: (List<SongItem>) -> List<SongItem> = { it }
): LyricLibrary = LyricLibrary(
    sequence {
        playlists.forEach { playlist ->
            val name = SystemLocalPlaylists.displayName(playlist.id, playlist.name, context) ?: playlist.name
            yieldAll(playlist.songs.toList().map { LyricLibrarySong(it, name) })
        }
        favorites.filterNot { it.isDeleted }.forEach { favorite ->
            yieldAll(visible(favorite.songs).map { LyricLibrarySong(it, favorite.name) })
        }
        yieldAll(visible(downloads).map { LyricLibrarySong(it, context.getString(CoreCommonR.string.downloaded_songs)) })
        yieldAll(visible(history.map { it.toSongItem() }).map { LyricLibrarySong(it, context.getString(CoreCommonR.string.library_recent_played)) })
    }
)
