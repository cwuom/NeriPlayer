package moe.ouom.neriplayer.platform.playlistimport.source

import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.link.PlaylistImportLink
import moe.ouom.neriplayer.platform.playlistimport.link.findKugouCollectionLink
import moe.ouom.neriplayer.platform.playlistimport.link.recognizePlaylistImportLink
import okhttp3.OkHttpClient

/**
 * 把分享链接展开成歌曲条目。
 *
 * QQ 音乐、酷狗、酷我走不带登录态的公开接口。网易云歌单和 B 站收藏夹用的是应用里已登录的账号，
 * 所以除了公开歌单，账号自己看得到的私密歌单、收藏夹也读得出来；没登录时只能读公开的。
 */
class PlaylistImportLinkResolver(
    httpClient: OkHttpClient,
    neteaseClient: NeteaseClient,
    biliClient: BiliClient
) {
    private val http = ImportHttp(httpClient)
    private val netease = NeteaseImportSource(neteaseClient)
    private val qq = QQImportSource(http)
    private val kugou = KugouImportSource(http)
    private val kuwo = KuwoImportSource(http)
    private val bili = BiliImportSource(biliClient)

    /** 取不到任何歌曲一律抛 [PlaylistImportLinkException]，界面据此提示这条链接没能导入 */
    suspend fun resolve(link: PlaylistImportLink): RemoteImportPlaylist {
        val playlist = try {
            load(link, followShortLink = true)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            throw PlaylistImportLinkException("${link.javaClass.simpleName}: ${error.message}", error)
        }
        if (playlist == null || playlist.entries.isEmpty()) {
            throw PlaylistImportLinkException("${link.javaClass.simpleName}: empty")
        }
        return playlist
    }

    private suspend fun load(link: PlaylistImportLink, followShortLink: Boolean): RemoteImportPlaylist? {
        return when (link) {
            is PlaylistImportLink.NeteasePlaylist -> netease.playlist(link.id)
            is PlaylistImportLink.NeteaseAlbum -> netease.album(link.id)
            is PlaylistImportLink.QQPlaylist -> qq.playlist(link.id)
            is PlaylistImportLink.KugouSpecial -> kugou.special(link.id)
            is PlaylistImportLink.KugouCollection -> kugou.collection(link.gcid)
            is PlaylistImportLink.KugouGlobalCollection -> kugou.globalCollection(link.globalCollectionId)
            is PlaylistImportLink.KugouCode -> kugou.code(link.code)
            is PlaylistImportLink.KuwoPlaylist -> kuwo.playlist(link.id)
            is PlaylistImportLink.BiliFavorite -> bili.favorite(link.mediaId)
            is PlaylistImportLink.NeteaseSong -> singleSong(PlaylistImportEntry(title = "", neteaseSongId = link.id))
            is PlaylistImportLink.QQSong -> singleSong(PlaylistImportEntry(title = "", qqSongMid = link.mid))
            is PlaylistImportLink.BiliVideo ->
                singleSong(PlaylistImportEntry(title = "", biliBvid = link.bvid, biliPage = link.page))
            is PlaylistImportLink.Short ->
                if (followShortLink) expandShortLink(link.url)?.let { load(it, followShortLink = false) } else null
        }
    }

    private fun singleSong(entry: PlaylistImportEntry) = RemoteImportPlaylist(name = "", entries = listOf(entry))

    private suspend fun expandShortLink(url: String): PlaylistImportLink? {
        val page = http.fetch(url, mapOf("User-Agent" to IMPORT_MOBILE_USER_AGENT))
        return resolveShortLinkTarget(page.finalUrl, page.body)
    }
}

/** 先看跳转后的地址，认不出来再到页面内容里找酷狗的歌单号 */
internal fun resolveShortLinkTarget(finalUrl: String, body: String): PlaylistImportLink? {
    val direct = recognizePlaylistImportLink(finalUrl)?.takeIf { it !is PlaylistImportLink.Short }
    return direct ?: findKugouCollectionLink(finalUrl) ?: findKugouCollectionLink(body)
}
