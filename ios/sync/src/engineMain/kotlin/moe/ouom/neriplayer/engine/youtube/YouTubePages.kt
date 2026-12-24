package moe.ouom.neriplayer.engine.youtube

import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorDetail
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorItem
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorItemType
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorItemsPage
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicHomeShelf
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicLibraryPlaylist
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicPlaylistDetail
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicPlaylistPage
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicSearchFilter
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicSearchResult
import moe.ouom.neriplayer.platform.youtube.api.client.youTubeMusicNotice
import moe.ouom.neriplayer.platform.youtube.api.parser.YouTubeMusicParser
import moe.ouom.neriplayer.platform.youtube.api.protocol.YouTubeMusicSearchParams
import org.json.JSONObject

class YouTubeRows<T>(val items: List<T>, val next: String?)

/** 用安卓的解析器读 YouTube Music 的接口返回，入参都是响应原文 */
object YouTubePages {
    fun searchParams(filter: YouTubeMusicSearchFilter): String = YouTubeMusicSearchParams.forFilter(filter)

    fun videos(json: String): YouTubeRows<YouTubeMusicSearchResult> = rows(json) { YouTubeMusicParser.parseVideoSearchResults(it, Int.MAX_VALUE) }

    fun collections(json: String, type: YouTubeMusicCreatorItemType): YouTubeRows<YouTubeMusicCreatorItem> =
        rows(json) { YouTubeMusicParser.parseCollectionSearchResults(it, type, Int.MAX_VALUE) }

    fun creators(json: String): YouTubeRows<YouTubeMusicCreatorSummary> = rows(json) { YouTubeMusicParser.parseCreatorSearchResults(it, Int.MAX_VALUE) }

    private fun <T> rows(json: String, parse: (JSONObject) -> List<T>): YouTubeRows<T> {
        val root = JSONObject(json)
        return YouTubeRows(parse(root), YouTubeMusicParser.extractSearchContinuation(root)?.ifBlank { null })
    }

    /** 歌单和专辑的第一页；专辑里的歌常常不写歌手，用专辑的补上 */
    fun playlist(json: String, browseId: String, title: String, subtitle: String, cover: String): Pair<YouTubeMusicPlaylistDetail, String?> {
        val root = JSONObject(json)
        val detail = YouTubeMusicParser.parsePlaylistDetail(root, browseId, title, subtitle, cover)
        val page = YouTubeMusicParser.parsePlaylistPage(root)
        val artist = if (browseId.startsWith(ALBUM_PREFIX)) YouTubeMusicParser.parseAlbumArtist(root) else ""
        val tracks = page.tracks.map { if (it.artist.isBlank() && artist.isNotBlank()) it.copy(artist = artist) else it }
        return detail.copy(tracks = tracks, subtitle = detail.subtitle.ifBlank { artist }) to page.continuation?.ifBlank { null }
    }

    fun playlistMore(json: String): YouTubeMusicPlaylistPage = YouTubeMusicParser.parsePlaylistPage(JSONObject(json))

    fun creator(json: String, summary: YouTubeMusicCreatorSummary): YouTubeMusicCreatorDetail =
        YouTubeMusicParser.parseCreatorDetail(JSONObject(json), summary)

    fun creatorItems(json: String, title: String, isContinuation: Boolean): YouTubeMusicCreatorItemsPage = JSONObject(json).let { root ->
        if (isContinuation) YouTubeMusicParser.parseCreatorItemsContinuation(root) else YouTubeMusicParser.parseCreatorItemsPage(root, title)
    }

    /** 首页的几排推荐，[YouTubeRows.next] 用来取后面几排 */
    fun home(json: String): YouTubeRows<YouTubeMusicHomeShelf> = JSONObject(json).let { root ->
        val shelves = YouTubeMusicParser.parseHomeShelfPages(root).map { shelf ->
            YouTubeMusicHomeShelf(shelf.title, shelf.items.distinctBy { Triple(it.title, it.browseId, it.videoId) })
        }
        YouTubeRows(shelves.filter { it.items.isNotEmpty() }, YouTubeMusicParser.extractHomeContinuation(root)?.ifBlank { null })
    }

    /** 平台不给内容时说的原因，例如所在地区只对会员开放 */
    fun notice(json: String): String? = JSONObject(json).youTubeMusicNotice()?.text

    /** 账号里的歌单 */
    fun library(json: String): YouTubeRows<YouTubeMusicLibraryPlaylist> = JSONObject(json).let { root ->
        YouTubeRows(YouTubeMusicParser.parseLibraryPlaylists(root), YouTubeMusicParser.extractLibraryContinuation(root)?.ifBlank { null })
    }

    /** 账号里关注的歌手；页面里没有歌手一栏时返回 null */
    fun followed(json: String): YouTubeRows<YouTubeMusicCreatorSummary>? =
        YouTubeMusicParser.parseFollowedArtistsPage(JSONObject(json))?.let { YouTubeRows(it.artists, it.continuation?.ifBlank { null }) }

    /** 首页里能当歌单打开的那些卡片 */
    fun homePlaylists(json: String): YouTubeRows<YouTubeMusicLibraryPlaylist> =
        home(json).let { YouTubeRows(YouTubeMusicParser.parseHomePlaylistRecommendations(it.items, Int.MAX_VALUE), it.next) }

    /** 播放页里歌词那一栏的编号，没有歌词时是 null */
    fun lyricsPage(json: String): String? = YouTubeMusicParser.parseLyricsBrowseId(JSONObject(json))

    fun lyrics(json: String): String? = YouTubeMusicParser.parseLyrics(JSONObject(json))?.lyrics

    private const val ALBUM_PREFIX = "MPRE"
}
