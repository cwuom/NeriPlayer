package moe.ouom.neriplayer.core.di

import java.io.File
import moe.ouom.neriplayer.data.local.lyrics.CachedLyricSearch
import moe.ouom.neriplayer.data.local.lyrics.LyricLibrarySong
import moe.ouom.neriplayer.data.local.lyrics.OnlineLyricSearch
import moe.ouom.neriplayer.platform.netease.NeteasePlaylistCacheRepository
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.search.api.SearchApi
import moe.ouom.neriplayer.platform.search.lyrics.NeteaseLyricSongSource
import moe.ouom.neriplayer.platform.search.lyrics.QQMusicLyricSongSource

/** 媒体库按歌词找歌的两条路：先看本机存过的歌词，再请平台认歌名 */
internal class LibraryLyrics(val cached: CachedLyricSearch, val online: OnlineLyricSearch)

internal fun createLibraryLyrics(
    lyricsDirectory: File,
    playlists: NeteasePlaylistCacheRepository,
    netease: NeteaseClient,
    qqMusic: SearchApi
): LibraryLyrics {
    val cachedSongs: suspend (Collection<Long>, Collection<String>) -> List<LyricLibrarySong> = { ids, titles ->
        playlists.findSongs(ids, titles).map { (song, playlist) -> LyricLibrarySong(song, playlist) }
    }
    return LibraryLyrics(
        cached = CachedLyricSearch(lyricsDirectory, { ids -> cachedSongs(ids, emptyList()) }),
        online = OnlineLyricSearch(listOf(NeteaseLyricSongSource(netease), QQMusicLyricSongSource(qqMusic)), cachedSongs)
    )
}
