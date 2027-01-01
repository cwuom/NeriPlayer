package moe.ouom.neriplayer.core.di

import java.io.File
import moe.ouom.neriplayer.data.local.lyrics.CachedLyricSearch
import moe.ouom.neriplayer.data.local.lyrics.LyricLibrarySong
import moe.ouom.neriplayer.data.local.lyrics.LyricPlace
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
    qqMusic: SearchApi
): LibraryLyrics {
    val cachedSongs: suspend (Collection<Long>, Collection<String>) -> List<LyricLibrarySong> = { ids, titles ->
        playlists.findSongs(ids, titles).map { found ->
            val name = found.playlistTitle.orEmpty()
            // 没有名字的在选歌单的菜单里认不出来
            val source = LyricPlace.NETEASE.takeIf { found.playlistId != null && name.isNotBlank() }
            LyricLibrarySong(found.song, LyricPlace(name, source, found.playlistId ?: 0L))
        }
    }
    // 输入的歌词不该和账号连在一起，这里用一个从不登录的客户端
    val anonymous = NeteaseLyricSongSource { NeteaseClient { error("Lyric search never posts comments") } }
    return LibraryLyrics(
        cached = CachedLyricSearch(lyricsDirectory, { ids -> cachedSongs(ids, emptyList()) }),
        online = OnlineLyricSearch(listOf(anonymous, QQMusicLyricSongSource(qqMusic)), cachedSongs)
    )
}
