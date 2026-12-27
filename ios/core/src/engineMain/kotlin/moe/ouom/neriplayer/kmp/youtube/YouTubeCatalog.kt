package moe.ouom.neriplayer.kmp.youtube

import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorBrowseEndpoint
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorItem
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorItemType
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicHomeItem
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicLibraryPlaylist
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicPlaylistTrack
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicSearchFilter
import moe.ouom.neriplayer.engine.account.AccountShelf
import moe.ouom.neriplayer.engine.youtube.YouTubePages
import moe.ouom.neriplayer.engine.youtube.YouTubeRows
import moe.ouom.neriplayer.kmp.model.CollectionDetail
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.DetailSection
import moe.ouom.neriplayer.kmp.model.FeedPage
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.SearchKind
import moe.ouom.neriplayer.kmp.model.SearchPage
import moe.ouom.neriplayer.kmp.model.SectionKind
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException

/** YouTube Music 的歌单、专辑和歌手页，页面解析与安卓共用。翻页游标是平台给的续页标记 */
internal class YouTubeCatalog(private val api: YouTubeApi) {
    suspend fun search(keyword: String, kind: SearchKind, cursor: String?): SearchPage = when (kind) {
        SearchKind.SONGS -> api.search(keyword, cursor)
        SearchKind.VIDEOS -> YouTubePages.videos(find(keyword, YouTubeMusicSearchFilter.Video, cursor)).let { rows ->
            page(rows.next, songs = rows.items.map { it.run { song(videoId, title, artist, album, durationMs, coverUrl) } })
        }
        SearchKind.ALBUMS -> collections(keyword, YouTubeMusicSearchFilter.Album, YouTubeMusicCreatorItemType.Album, cursor)
        SearchKind.ARTISTS -> YouTubePages.creators(find(keyword, YouTubeMusicSearchFilter.Creator, cursor)).let { rows ->
            page(rows.next, rows.items.map { it.toRef() })
        }
        SearchKind.PLAYLISTS -> {
            val community = collections(keyword, YouTubeMusicSearchFilter.CommunityPlaylist, YouTubeMusicCreatorItemType.Playlist, cursor)
            // 官方精选只有一小批，放在第一页最前面
            if (cursor != null) community else {
                val featured = collections(keyword, YouTubeMusicSearchFilter.FeaturedPlaylist, YouTubeMusicCreatorItemType.Playlist, null)
                community.copy(collections = (featured.collections + community.collections).distinctBy { it.key })
            }
        }
        SearchKind.PODCASTS -> SearchPage()
    }

    private suspend fun find(keyword: String, filter: YouTubeMusicSearchFilter, cursor: String?): String = api.music("search") {
        if (cursor == null) {
            put("query", keyword)
            put("params", YouTubePages.searchParams(filter))
        } else put("continuation", cursor)
    }

    private suspend fun collections(keyword: String, filter: YouTubeMusicSearchFilter, type: YouTubeMusicCreatorItemType, cursor: String?): SearchPage =
        YouTubePages.collections(find(keyword, filter, cursor), type).let { rows -> page(rows.next, rows.items.mapNotNull { it.toRef() }) }

    private fun page(next: String?, collections: List<CollectionRef> = emptyList(), songs: List<Song> = emptyList()): SearchPage =
        SearchPage(songs, collections, hasMore = next != null, cursor = next)

    suspend fun detail(ref: CollectionRef): CollectionDetail = if (ref.kind == CollectionKind.ARTIST) creator(ref) else playlist(ref)

    private suspend fun playlist(ref: CollectionRef): CollectionDetail {
        val (detail, next) = YouTubePages.playlist(browse(ref.id), ref.id, ref.title, ref.subtitle, ref.coverUrl.orEmpty())
        return CollectionDetail(
            ref.copy(
                title = detail.title, subtitle = detail.subtitle, coverUrl = YouTubeApi.largeThumbnail(detail.coverUrl) ?: ref.coverUrl,
                trackCount = detail.trackCount ?: detail.tracks.size, ownerId = detail.playlistId
            ),
            songs = detail.tracks.map { it.toSong(ref, detail.title) }, next = next
        )
    }

    /** 歌单的后面几页，或者歌手某一栏的全部内容 */
    suspend fun more(ref: CollectionRef, cursor: String?): SearchPage {
        if (ref.kind != CollectionKind.CREATOR_ITEMS) {
            val page = YouTubePages.playlistMore(api.music("browse") { put("continuation", cursor) })
            return page(page.continuation?.ifBlank { null }, songs = page.tracks.map { it.toSong(ref, ref.title) })
        }
        val text = if (cursor == null) browse(ref.id, ref.ownerId) else api.music("browse") { put("continuation", cursor) }
        val items = YouTubePages.creatorItems(text, ref.title, isContinuation = cursor != null)
        return page(items.continuation?.ifBlank { null }, items.items.mapNotNull { it.toRef() }, items.items.mapNotNull { it.toSong() })
    }

    private suspend fun creator(ref: CollectionRef): CollectionDetail {
        val summary = YouTubeMusicCreatorSummary(ref.id, ref.title, ref.subtitle, ref.coverUrl.orEmpty())
        val detail = YouTubePages.creator(browse(ref.id), summary)
        // 热门歌曲直接列在页面上，其余每栏横着放
        val top = detail.sections.firstOrNull { section -> section.items.all { it.type == YouTubeMusicCreatorItemType.Song } }
        return CollectionDetail(
            ref.copy(
                title = detail.header.title, coverUrl = YouTubeApi.largeThumbnail(detail.header.coverUrl) ?: ref.coverUrl,
                subtitle = detail.header.subscriberCountText.ifBlank { detail.header.subtitle }
            ),
            description = detail.header.description,
            songs = top?.items.orEmpty().mapNotNull { it.toSong() },
            sections = detail.sections.filter { it !== top }.map { section ->
                DetailSection(
                    SectionKind.OTHER, section.items.mapNotNull { it.toRef() }, section.items.mapNotNull { it.toSong() }, section.title,
                    more = section.moreEndpoint?.toRef(section.title)
                )
            },
            allSongs = top?.moreEndpoint?.toRef(detail.header.title)
        )
    }

    /** 首页推荐；登录后按账号推荐，没登录是大家都在听的 */
    suspend fun home(cursor: String?): FeedPage {
        val text = if (cursor == null) browse(HOME) else api.music("browse") { put("continuation", cursor) }
        val rows = YouTubePages.home(text)
        val sections = rows.items.map { shelf ->
            DetailSection(SectionKind.OTHER, shelf.items.mapNotNull { it.toRef() }, shelf.items.mapNotNull { it.toSong() }, shelf.title)
        }
        val shown = sections.filter { it.collections.isNotEmpty() || it.songs.isNotEmpty() }
        return FeedPage(shown, rows.next, if (shown.isEmpty() && rows.next == null) YouTubePages.notice(text) else null)
    }

    suspend fun library(): List<CollectionRef> = everything(LIBRARY, isWhole = false, YouTubePages::library).map { list ->
        CollectionRef(
            Platform.YOUTUBE, CollectionKind.PLAYLIST, list.browseId, list.title, list.subtitle, YouTubeApi.largeThumbnail(list.coverUrl),
            trackCount = list.trackCount ?: 0, ownerId = list.playlistId
        )
    }.distinctBy { it.key }

    /** 账号里自己的和收藏来的歌单，平台怎么给就怎么给。没能读完就抛出 */
    suspend fun shelves(): List<AccountShelf> = everything(LIBRARY, isWhole = true, YouTubePages::library).map { list ->
        AccountShelf(
            list.playlistId.ifBlank { list.browseId.removePrefix(PLAYLIST_PREFIX) }, list.title, list.trackCount ?: 0,
            YouTubeApi.largeThumbnail(list.coverUrl), list.saved
        )
    }.distinctBy { it.id }

    /** 歌单里的全部歌曲，以账号的身份取。没能读到最后一页就抛出，照着缺了一截的名单改歌单会出错 */
    suspend fun wholePlaylist(playlistId: String): List<Song> {
        val ref = CollectionRef(Platform.YOUTUBE, CollectionKind.PLAYLIST, "$PLAYLIST_PREFIX${playlistId.removePrefix(PLAYLIST_PREFIX)}", "")
        val (detail, first) = YouTubePages.playlist(api.music("browse", personal = true) { put("browseId", ref.id) }, ref.id, "", "", "")
        val songs = detail.tracks.mapTo(ArrayList()) { it.toSong(ref, detail.title) }
        val seen = HashSet<String>()
        var cursor = first
        while (cursor != null) {
            val token = cursor
            if (!seen.add(token) || seen.size > MAX_PLAYLIST_PAGES) throw NeriException(ErrorKind.BAD_RESPONSE, "the playlist $playlistId could not be read completely, try again later")
            val page = YouTubePages.playlistMore(api.music("browse", personal = true) { put("continuation", token) })
            page.tracks.mapTo(songs) { it.toSong(ref, detail.title) }
            cursor = page.continuation?.ifBlank { null }
        }
        return songs
    }

    /** [isWhole] 时没能读完就抛出 */
    suspend fun followed(isWhole: Boolean = false): List<CollectionRef> = everything(FOLLOWED, isWhole) { text ->
        YouTubePages.followed(text) ?: throw NeriException(ErrorKind.BAD_RESPONSE, "youtube gave no followed artists")
    }.map { it.toRef() }.distinctBy { it.key }

    /** 账号里的一整份列表。同一个续页标记出现第二次就停，免得平台出错时一直请求 */
    private suspend fun <T> everything(id: String, isWhole: Boolean, parse: (String) -> YouTubeRows<T>): List<T> {
        val items = ArrayList<T>()
        val seen = HashSet<String>()
        var cursor: String? = null
        do {
            val token = cursor
            val rows = parse(api.music("browse", personal = true) { if (token == null) put("browseId", id) else put("continuation", token) })
            items += rows.items
            cursor = rows.next?.takeIf(seen::add)
            if (isWhole && rows.next != null && (cursor == null || seen.size >= MAX_PAGES)) {
                throw NeriException(ErrorKind.BAD_RESPONSE, "youtube did not send every page")
            }
        } while (cursor != null && seen.size < MAX_PAGES)
        return items
    }

    /** 首页推荐的歌单。和安卓一样只看前两屏 */
    suspend fun recommended(): List<YouTubeMusicLibraryPlaylist> {
        val first = YouTubePages.homePlaylists(browse(HOME))
        val second = first.next?.let { token -> YouTubePages.homePlaylists(api.music("browse") { put("continuation", token) }) }
        return (first.items + second?.items.orEmpty()).distinctBy { it.browseId }
    }

    /** 平台自己的歌词，没有时间。没有歌词时是 null */
    suspend fun lyrics(videoId: String): String? {
        val page = YouTubePages.lyricsPage(api.music("next") { put("videoId", videoId); put("isAudioOnly", true) }) ?: return null
        return YouTubePages.lyrics(browse(page))
    }

    private fun YouTubeMusicHomeItem.toRef(): CollectionRef? {
        if (videoId.isNotBlank()) return null
        val kind = when {
            pageType.endsWith("_ALBUM") || pageType.endsWith("_AUDIOBOOK") -> CollectionKind.ALBUM
            pageType.endsWith("_PLAYLIST") -> CollectionKind.PLAYLIST
            pageType.endsWith("_ARTIST") || pageType.endsWith("_USER_CHANNEL") -> CollectionKind.ARTIST
            else -> return null
        }
        return CollectionRef(
            Platform.YOUTUBE, kind, browseId.ifBlank { return null }, title, subtitle, YouTubeApi.largeThumbnail(coverUrl),
            ownerId = if (kind == CollectionKind.PLAYLIST) browseId.removePrefix(PLAYLIST_PREFIX) else ""
        )
    }

    private fun YouTubeMusicHomeItem.toSong(): Song? =
        if (videoId.isBlank()) null else song(videoId, title, artist.ifBlank { subtitle.substringBefore(" • ") }, album, durationMs, coverUrl)

    private suspend fun browse(id: String, params: String = ""): String = api.music("browse") {
        put("browseId", id)
        if (params.isNotEmpty()) put("params", params)
    }

    private fun YouTubeMusicCreatorBrowseEndpoint.toRef(title: String): CollectionRef? {
        val isPlaylist = browseId.startsWith(PLAYLIST_PREFIX)
        return CollectionRef(
            Platform.YOUTUBE, if (isPlaylist) CollectionKind.PLAYLIST else CollectionKind.CREATOR_ITEMS, browseId.ifBlank { return null }, title,
            ownerId = if (isPlaylist) browseId.removePrefix(PLAYLIST_PREFIX) else params
        )
    }

    private fun YouTubeMusicCreatorSummary.toRef() =
        CollectionRef(Platform.YOUTUBE, CollectionKind.ARTIST, browseId, title, subtitle, YouTubeApi.largeThumbnail(coverUrl))

    private fun YouTubeMusicCreatorItem.toRef(): CollectionRef? {
        val kind = when (type) {
            YouTubeMusicCreatorItemType.Album -> CollectionKind.ALBUM
            YouTubeMusicCreatorItemType.Playlist -> CollectionKind.PLAYLIST
            YouTubeMusicCreatorItemType.Creator -> CollectionKind.ARTIST
            YouTubeMusicCreatorItemType.Song, YouTubeMusicCreatorItemType.Video -> return null
        }
        return CollectionRef(Platform.YOUTUBE, kind, browseId.ifBlank { return null }, title, subtitle, YouTubeApi.largeThumbnail(coverUrl), ownerId = playlistId)
    }

    private fun YouTubeMusicCreatorItem.toSong(): Song? = if (videoId.isBlank()) null else song(videoId, title, artist, album, durationMs, coverUrl)

    private fun YouTubeMusicPlaylistTrack.toSong(ref: CollectionRef, title: String) = song(
        videoId, this.title, artist.ifBlank { ref.subtitle.takeIf { ref.kind == CollectionKind.ALBUM }.orEmpty() },
        album.ifBlank { title.takeIf { ref.kind == CollectionKind.ALBUM }.orEmpty() }, durationMs, coverUrl.ifBlank { ref.coverUrl.orEmpty() }
    )

    private fun song(id: String, title: String, artist: String, album: String, durationMs: Long, cover: String) =
        Song(Platform.YOUTUBE, id, title, artist, album = album, durationMs = durationMs, coverUrl = YouTubeApi.largeThumbnail(cover))

    companion object {
        /** 歌单页的编号比歌单自己的编号多这两个字母 */
        const val PLAYLIST_PREFIX = "VL"
        private const val HOME = "FEmusic_home"
        private const val LIBRARY = "FEmusic_liked_playlists"
        private const val FOLLOWED = "FEmusic_library_corpus_artists"
        private const val MAX_PAGES = 20
        private const val MAX_PLAYLIST_PAGES = 200
    }
}
