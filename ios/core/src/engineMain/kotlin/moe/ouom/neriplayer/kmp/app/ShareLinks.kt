package moe.ouom.neriplayer.kmp.app

import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.platform.playlistimport.link.PlaylistImportLink
import moe.ouom.neriplayer.platform.playlistimport.link.extractPlaylistImportUrls
import moe.ouom.neriplayer.platform.playlistimport.link.recognizePlaylistImportLink

/** 从分享的链接或整段文字里认出歌单、专辑、收藏夹。识别规则与安卓的导入歌单相同，另外认 UP 主和 YouTube 歌手 */
internal class ShareLinks(private val http: HttpTransport) {
    /** 短链要跟着跳转才知道指向什么 */
    suspend fun expand(url: String): String = http.execute(HttpRequest(url = url, headers = mapOf("User-Agent" to MOBILE_AGENT))).finalUrl

    suspend fun collection(text: String): CollectionRef? {
        for (url in extractPlaylistImportUrls(text)) {
            page(url)?.let { return it }
            val link = recognizePlaylistImportLink(url) ?: continue
            if (link !is PlaylistImportLink.Short) return link.toRef() ?: continue
            val target = expand(link.url)
            (page(target) ?: recognizePlaylistImportLink(target)?.toRef())?.let { return it }
        }
        return null
    }

    private fun page(url: String): CollectionRef? {
        SEASON.find(url)?.let { match ->
            return CollectionRef(Platform.BILIBILI, CollectionKind.SEASON, match.groupValues.drop(2).first { it.isNotEmpty() }, "", ownerId = match.groupValues[1])
        }
        UPLOADER.find(url)?.let { return CollectionRef(Platform.BILIBILI, CollectionKind.ARTIST, it.groupValues[1], "") }
        return CHANNEL.find(url)?.let { CollectionRef(Platform.YOUTUBE, CollectionKind.ARTIST, it.groupValues[1], "") }
    }

    private fun PlaylistImportLink.toRef(): CollectionRef? = when (this) {
        is PlaylistImportLink.NeteasePlaylist -> CollectionRef(Platform.NETEASE, CollectionKind.PLAYLIST, id.toString(), "")
        is PlaylistImportLink.NeteaseAlbum -> CollectionRef(Platform.NETEASE, CollectionKind.ALBUM, id.toString(), "")
        is PlaylistImportLink.BiliFavorite -> CollectionRef(Platform.BILIBILI, CollectionKind.FAVORITE_FOLDER, mediaId.toString(), "")
        is PlaylistImportLink.BiliVideo -> CollectionRef(Platform.BILIBILI, CollectionKind.VIDEO, bvid, "")
        else -> null
    }

    private companion object {
        /** 后面不能再跟收藏夹、合集这些栏目 */
        val UPLOADER = Regex("""(?:space|m)\.bilibili\.com/(?:space/)?(\d+)/?(?:$|[?#]|dynamic|video|upload)""")
        val CHANNEL = Regex("""youtube\.com/(?:channel|browse)/(UC[\w-]+)""")
        val SEASON = Regex("""space\.bilibili\.com/(\d+)/(?:lists/(\d+)(?:\?\S*type=season)|channel/collectiondetail\?\S*sid=(\d+))""")
        const val MOBILE_AGENT = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"
    }
}
