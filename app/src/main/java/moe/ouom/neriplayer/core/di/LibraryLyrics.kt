package moe.ouom.neriplayer.core.di

import java.io.File
import moe.ouom.neriplayer.data.local.lyrics.CachedLyricSearch
import moe.ouom.neriplayer.data.local.lyrics.LyricLibrarySong
import moe.ouom.neriplayer.data.local.lyrics.LyricPlace
import moe.ouom.neriplayer.data.local.lyrics.OnlineLyricSearch
import moe.ouom.neriplayer.data.local.lyrics.OnlineNameSearch
import moe.ouom.neriplayer.data.local.lyrics.OnlineSongSearch
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.netease.NeteasePlaylistCacheRepository
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.search.api.SearchApi
import moe.ouom.neriplayer.platform.search.lyrics.QQMusicLyricSongSource
import moe.ouom.neriplayer.platform.search.lyrics.anonymousNeteaseLyrics
import moe.ouom.neriplayer.platform.search.names.BiliOtherNameSource
import moe.ouom.neriplayer.platform.search.names.NeteaseOtherNameSource
import moe.ouom.neriplayer.platform.search.names.QQMusicOtherNameSource
import okhttp3.OkHttpClient

/** 媒体库按歌词和译名找歌的两条路：先看本机存过的歌词，再请平台认歌名 */
internal class LibraryLyrics(val cached: CachedLyricSearch, val online: OnlineSongSearch)

internal fun createLibraryLyrics(
    lyricsDirectory: File,
    playlists: NeteasePlaylistCacheRepository,
    qqMusic: SearchApi,
    httpClient: OkHttpClient
): LibraryLyrics {
    val cachedSongs: suspend (Collection<Long>, Collection<String>) -> List<LyricLibrarySong> = { ids, titles ->
        playlists.findSongs(ids, titles).map { found ->
            val name = found.playlistTitle.orEmpty()
            // 没有名字的在选歌单的菜单里认不出来
            val source = LyricPlace.NETEASE.takeIf { found.playlistId != null && name.isNotBlank() }
            LyricLibrarySong(found.song, LyricPlace(name, source, found.playlistId ?: 0L))
        }
    }
    // 输入的字不该和账号连在一起，这里用从不登录的客户端
    val netease by lazy { NeteaseClient { error("Library search never posts comments") } }
    val bilibili = BiliOtherNameSource { BiliClient({ emptyMap() }, httpClient) }
    val names = listOf(NeteaseOtherNameSource { netease }, QQMusicOtherNameSource(qqMusic), bilibili)
    val lyrics = listOf(anonymousNeteaseLyrics { netease }, QQMusicLyricSongSource(qqMusic))
    return LibraryLyrics(
        cached = CachedLyricSearch(lyricsDirectory, { ids -> cachedSongs(ids, emptyList()) }),
        online = OnlineSongSearch(OnlineNameSearch(names, cachedSongs), OnlineLyricSearch(lyrics, cachedSongs))
    )
}
