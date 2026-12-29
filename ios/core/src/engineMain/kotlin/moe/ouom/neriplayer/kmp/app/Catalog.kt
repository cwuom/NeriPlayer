package moe.ouom.neriplayer.kmp.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.engine.links.LinkKind
import moe.ouom.neriplayer.engine.links.LinkReader
import moe.ouom.neriplayer.engine.links.LinkTarget
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.bilibili.BiliCharts
import moe.ouom.neriplayer.kmp.bilibili.BiliCollections
import moe.ouom.neriplayer.kmp.bilibili.BiliCreators
import moe.ouom.neriplayer.kmp.bilibili.BiliVideoId
import moe.ouom.neriplayer.kmp.library.DownloadRecord
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.mod.ModListEdits
import moe.ouom.neriplayer.kmp.mod.ModSourceDeeds
import moe.ouom.neriplayer.kmp.mod.ModSources
import moe.ouom.neriplayer.kmp.model.CollectionDetail
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.FeedPage
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.SearchKind
import moe.ouom.neriplayer.kmp.model.SearchPage
import moe.ouom.neriplayer.kmp.model.Shelf
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.percentEncode
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.net.parseJsonObject
import moe.ouom.neriplayer.kmp.net.string
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.NeteaseLibrary
import moe.ouom.neriplayer.kmp.netease.NeteaseLogin
import moe.ouom.neriplayer.kmp.netease.NeteasePodcasts
import moe.ouom.neriplayer.kmp.netease.runCatchingApi
import moe.ouom.neriplayer.kmp.subsonic.SubsonicApi
import moe.ouom.neriplayer.kmp.youtube.YouTubeCatalog

/** 链接指向一首歌，或者一张歌单、专辑、歌手页 */
class LinkContent internal constructor(val song: Song?, val collection: CollectionRef?)

/** 服务器专辑的几种排法；[RECENT] 和 [FREQUENT] 来自服务器自己的播放记录，[HIGHEST] 按评分 */
enum class ServerAlbumOrder(internal val type: String) {
    NEWEST("newest"), RECENT("recent"), FREQUENT("frequent"), HIGHEST("highest"), RANDOM("random"), ALPHABETICAL("alphabeticalByName")
}

/** 以前从视频页存下来的单 P 视频带着那一 P 的编号。[library] 里有那一份就接着用它，不然红心、下载和重复导入都认不出来 */
internal suspend fun BiliApi.video(ref: CollectionRef, library: LibraryStore): CollectionDetail {
    val detail = video(ref)
    val song = detail.songs.singleOrNull() ?: return detail
    val earlier = song.copy(partId = onlyPart(song.id) ?: return detail)
    return if (library.prefers(earlier.key, over = song.key)) detail.copy(songs = listOf(earlier)) else detail
}

/** 这首歌下载好的那份。单 P 视频有新旧两种编号，歌单里是一种、下载时是另一种也要找得到 */
internal suspend fun BiliApi.downloadOf(song: Song, library: LibraryStore): DownloadRecord? {
    library.download(song.key)?.let { return it }
    val part = (if (song.platform == Platform.BILIBILI) onlyPart(song.id) else null) ?: return null
    return when (song.partId) {
        0L -> library.download(song.copy(partId = part).key)
        part -> library.download(song.copy(partId = 0).key)
        else -> null
    }
}

/** 各平台的搜索、歌单、专辑和歌手页 */
class Catalog internal constructor(
    private val http: HttpTransport,
    private val netease: NeteaseApi,
    private val neteaseLibrary: NeteaseLibrary,
    private val podcasts: NeteasePodcasts,
    private val bili: BiliApi,
    private val youtube: YouTubeCatalog,
    private val subsonic: SubsonicApi,
    private val library: LibraryStore,
    private val neteaseLogin: () -> NeteaseLogin?,
    private val firstServer: () -> String?
) {
    /** 模组系统创建得晚一些，建好以后接上 */
    internal lateinit var mods: ModSources
    internal lateinit var modLists: ModListEdits
    internal var modDeeds: ModSourceDeeds? = null
    private val creators = BiliCreators(bili)
    private val folders = BiliCollections(bili)
    private val charts = BiliCharts(bili)
    private val shareLinks = ShareLinks(http)

    /** 网易云、B 站和服务器按 [page] 翻页，YouTube 和模组要带回上一页的 [cursor]。[serverId] 是哪台服务器或者模组的哪个来源 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun search(platform: Platform, keyword: String, kind: SearchKind, page: Int, cursor: String?, serverId: String?): SearchPage = guarded {
        modLists.search(platform, serverId, keyword, isFirstPage = page == 0 && cursor == null) { words -> find(platform, words, kind, page, cursor, serverId) }
    }

    /** 在模组的一个来源里搜某一类，[kindId] 是 [ModSources] 列出来的 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun searchMods(sourceId: String, kindId: String, keyword: String, cursor: String?): SearchPage = guarded {
        modLists.search(Platform.MOD, sourceId, keyword, isFirstPage = cursor == null) { words -> mods.search(sourceId, words, kindId, cursor) }
    }

    private suspend fun find(platform: Platform, keyword: String, kind: SearchKind, page: Int, cursor: String?, serverId: String?): SearchPage =
        when (platform) {
            Platform.NETEASE -> netease.search(keyword, kind, page)
            Platform.BILIBILI -> if (kind == SearchKind.ARTISTS) creators.search(keyword, page) else bili.search(keyword, page)
            Platform.YOUTUBE -> youtube.search(keyword, kind, cursor)
            Platform.SUBSONIC -> subsonic.search(
                serverId ?: firstServer() ?: throw NeriException(ErrorKind.LOGIN_REQUIRED, "no music server"), keyword, kind, page
            )
            Platform.MOD -> serverId?.let { mods.search(it, keyword, kindId = null, cursor) } ?: SearchPage()
            Platform.LOCAL -> {
                val words = keyword.lowercase().split(' ').filter { it.isNotBlank() }
                SearchPage(
                    songs = (library.localSongs() + library.downloads().map { it.song }).distinctBy { it.key }.filter { song ->
                        val text = "${song.title} ${song.artist} ${song.album}".lowercase()
                        words.all { it in text }
                    }
                )
            }
        }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun detail(ref: CollectionRef): CollectionDetail = guarded {
        when (ref.platform) {
            Platform.NETEASE -> when (ref.kind) {
                CollectionKind.ALBUM -> netease.album(ref)
                CollectionKind.ARTIST -> netease.artist(ref)
                CollectionKind.CLOUD_DRIVE -> neteaseLibrary.cloudDrive(ref, ownerSession(ref))
                CollectionKind.PODCAST -> podcasts.detail(ref)
                else -> netease.playlist(ref)
            }
            Platform.BILIBILI -> when (ref.kind) {
                CollectionKind.FAVORITE_FOLDER -> bili.favoriteFolder(ref)
                CollectionKind.SEASON, CollectionKind.SERIES, CollectionKind.WATCH_LATER -> folders.detail(ref)
                CollectionKind.ARTIST -> creators.detail(ref)
                CollectionKind.CHART -> charts.detail(ref)
                else -> bili.video(ref, library)
            }
            Platform.YOUTUBE -> youtube.detail(ref)
            Platform.SUBSONIC -> subsonic.detail(ref)
            Platform.MOD -> mods.detail(ref)
            Platform.LOCAL -> throw NeriException(ErrorKind.UNAVAILABLE, "no detail page for ${ref.platform.name}")
        }
    }

    /** 云盘的编号就是账号，现在登录的不是这个人时不能拿别人的顶上 */
    private fun ownerSession(ref: CollectionRef): Any =
        neteaseLogin()?.takeIf { it.userId.toString() == ref.id }?.session ?: throw NeriException(ErrorKind.LOGIN_REQUIRED, "not signed in to the account of this cloud drive")

    /**
     * 详情页的下一页，[cursor] 是上一页给的；
     * [CollectionKind.CREATOR_ITEMS] 没有详情，第一页也从这里取，此时 [cursor] 为空
     */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun more(ref: CollectionRef, cursor: String?): SearchPage = guarded {
        val isItems = ref.kind == CollectionKind.CREATOR_ITEMS
        when (ref.platform) {
            Platform.NETEASE -> (cursor?.toIntOrNull() ?: 0).let {
                when {
                    ref.kind == CollectionKind.PODCAST -> podcasts.programs(ref.id, it)
                    isItems -> netease.artistAlbums(ref.id, it)
                    else -> netease.artistSongs(ref.id, it)
                }
            }
            Platform.BILIBILI -> (cursor?.toIntOrNull() ?: 1).let { if (isItems) creators.contents(ref, it) else creators.videos(ref, it) }
            Platform.YOUTUBE -> youtube.more(ref, cursor)
            Platform.MOD -> mods.more(ref, cursor)
            Platform.SUBSONIC -> if (ref.kind == CollectionKind.GENRE) subsonic.genreSongs(ref, cursor?.toIntOrNull() ?: 0) else SearchPage()
            Platform.LOCAL -> SearchPage()
        }
    }

    /** 服务器上的专辑。随机的一次给一批，没有下一页 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun serverAlbums(serverId: String, order: ServerAlbumOrder, page: Int): SearchPage = guarded {
        val albums = subsonic.albums(serverId, order.type, page, SERVER_PAGE)
        SearchPage(collections = albums, hasMore = order != ServerAlbumOrder.RANDOM && albums.size >= SERVER_PAGE)
    }

    /** 搜索词为空时服务器会列出全部歌曲 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun serverSongs(serverId: String, page: Int): SearchPage = guarded { subsonic.search(serverId, "", SearchKind.SONGS, page) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun serverRandomSongs(serverId: String): List<Song> = guarded { subsonic.randomSongs(serverId) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun serverArtists(serverId: String): List<CollectionRef> = guarded { subsonic.artists(serverId) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun serverFavorites(serverId: String): List<Song> = guarded { subsonic.starred(serverId).songs }

    /** B 站音乐榜的首页卡片 */
    internal suspend fun biliCharts(): List<CollectionRef> = charts.all()

    /** YouTube Music 首页的几排推荐，[cursor] 为空时从头取 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun youtubeHome(cursor: String?): FeedPage = guarded { withContext(Dispatchers.Default) { youtube.home(cursor) } }

    /** 历史日推的可选日期，新的在前；不是会员时为空 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun dailyDates(): List<String> = guarded { runCatchingApi { netease.dailyHistoryDates() }.orEmpty() }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun dailySongs(date: String): Shelf = guarded { netease.dailyHistory(date) }

    /** 从分享的链接或整段文字里认出歌曲、歌单、歌手等，认不出来返回空 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun openLink(text: String): LinkContent? = guarded {
        val target = LinkReader.read(text)
        val resolved = if (target?.kind == LinkKind.SHORT) LinkReader.read(shareLinks.expand(target.id)) else target
        resolved?.open() ?: shareLinks.collection(text)?.let { LinkContent(null, it) } ?: modDeeds?.open(text)
    }

    private suspend fun LinkTarget.open(): LinkContent? = when (kind) {
        LinkKind.NETEASE_SONG -> netease.songDetails(listOf(id.toLong())).firstOrNull()?.let { LinkContent(it, null) }
        LinkKind.NETEASE_PLAYLIST -> page(Platform.NETEASE, CollectionKind.PLAYLIST)
        LinkKind.NETEASE_ARTIST -> page(Platform.NETEASE, CollectionKind.ARTIST)
        LinkKind.BILI_VIDEO -> video(id.toLongOrNull()?.let(BiliVideoId::fromAid) ?: id)
        LinkKind.BILI_FOLDER -> page(Platform.BILIBILI, CollectionKind.FAVORITE_FOLDER)
        LinkKind.BILI_SEASON -> page(Platform.BILIBILI, CollectionKind.SEASON)
        LinkKind.YOUTUBE_PLAYLIST -> LinkContent(
            null, CollectionRef(Platform.YOUTUBE, CollectionKind.PLAYLIST, YouTubeCatalog.PLAYLIST_PREFIX + id, "", ownerId = id)
        )
        LinkKind.YOUTUBE_VIDEO -> LinkContent(youtubeVideo(id) ?: Song(Platform.YOUTUBE, id, title = id, artist = "", coverUrl = youtubeCover(id)), null)
        LinkKind.SHORT -> null
    }

    private fun LinkTarget.page(platform: Platform, kind: CollectionKind) = LinkContent(null, CollectionRef(platform, kind, id, "", ownerId = owner))

    /** 只有一 P 的视频直接当成一首歌 */
    private suspend fun video(bvid: String): LinkContent {
        val detail = bili.video(CollectionRef(Platform.BILIBILI, CollectionKind.VIDEO, bvid, ""), library)
        return detail.songs.singleOrNull()?.let { LinkContent(it, null) } ?: LinkContent(null, detail.ref)
    }

    /** 只凭编号查一个视频的名字，查不到时是 null。这个接口不给时长 */
    internal suspend fun youtubeVideo(id: String): Song? {
        val page = percentEncode("https://www.youtube.com/watch?v=$id")
        val info = runCatchingApi { parseJsonObject(http.execute(HttpRequest("https://www.youtube.com/oembed?format=json&url=$page")).text()) }
        val title = info.string("title") ?: return null
        return Song(Platform.YOUTUBE, id, title, artist = info.string("author_name")?.removeSuffix(" - Topic").orEmpty(), coverUrl = youtubeCover(id))
    }

    private fun youtubeCover(id: String) = "https://i.ytimg.com/vi/$id/hqdefault.jpg"

    private companion object {
        const val SERVER_PAGE = 40
    }
}
