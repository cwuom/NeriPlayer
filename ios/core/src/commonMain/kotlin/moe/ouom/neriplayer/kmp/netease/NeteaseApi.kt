package moe.ouom.neriplayer.kmp.netease

import kotlin.time.Clock
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.CollectionDetail
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.DetailSection
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.SearchKind
import moe.ouom.neriplayer.kmp.model.SearchPage
import moe.ouom.neriplayer.kmp.model.SectionKind
import moe.ouom.neriplayer.kmp.model.Shelf
import moe.ouom.neriplayer.kmp.model.ShelfId
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.asText
import moe.ouom.neriplayer.kmp.net.bool
import moe.ouom.neriplayer.kmp.net.get
import moe.ouom.neriplayer.kmp.net.httpsUrl
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.items
import moe.ouom.neriplayer.kmp.net.list
import moe.ouom.neriplayer.kmp.net.long
import moe.ouom.neriplayer.kmp.net.path
import moe.ouom.neriplayer.kmp.net.string

internal data class NeteaseRawLyrics(
    val lrc: String?,
    val wordByWord: String?,
    val translation: String?,
    val wordTranslation: String?,
    val romanized: String? = null
)

internal data class NeteaseProfile(val userId: Long, val nickname: String, val avatarUrl: String?)

internal class NeteaseApi(private val transport: NeteaseTransport) {
    suspend fun search(keyword: String, kind: SearchKind, page: Int): SearchPage {
        val type = when (kind) {
            SearchKind.SONGS, SearchKind.VIDEOS -> 1
            SearchKind.ALBUMS -> 10
            SearchKind.ARTISTS -> 100
            SearchKind.PLAYLISTS -> 1000
            SearchKind.PODCASTS -> 1009
        }
        val root = searchRaw(keyword, type, offset = page * PAGE_SIZE).requireNeteaseOk("search")
        val result = root["result"]
        return when (kind) {
            SearchKind.SONGS, SearchKind.VIDEOS -> SearchPage(
                songs = result.list("songs").mapNotNull { it.toNeteaseSong() },
                hasMore = hasMore(result.int("songCount"), page)
            )
            SearchKind.ALBUMS -> SearchPage(
                collections = result.list("albums").mapNotNull { it.toNeteaseAlbum() },
                hasMore = hasMore(result.int("albumCount"), page)
            )
            SearchKind.ARTISTS -> SearchPage(
                collections = result.list("artists").mapNotNull { it.toNeteaseArtist() },
                hasMore = hasMore(result.int("artistCount"), page)
            )
            SearchKind.PODCASTS -> SearchPage(
                collections = result.list("djRadios").mapNotNull { it.toPodcast() },
                hasMore = hasMore(result.int("djRadiosCount"), page)
            )
            SearchKind.PLAYLISTS -> SearchPage(
                collections = result.list("playlists").mapNotNull { it.toNeteasePlaylist() },
                hasMore = hasMore(result.int("playlistCount"), page)
            )
        }
    }

    private fun hasMore(total: Int?, page: Int): Boolean = (total ?: 0) > (page + 1) * PAGE_SIZE

    /** 平台原样的回答，按歌词认歌的规则和安卓共用，由它去解析 */
    suspend fun searchReply(keyword: String, type: Int, limit: Int): String =
        searchRaw(keyword, type, offset = 0, limit = limit).requireNeteaseOk("search").toString()

    /** 网页搜索要求登录时改走客户端接口 */
    private suspend fun searchRaw(keyword: String, type: Int, offset: Int, limit: Int = PAGE_SIZE): JsonObject {
        val params: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {
            put("s", keyword)
            put("type", type.toString())
            put("limit", limit.toString())
            put("offset", offset.toString())
            put("total", "true")
        }
        val web = transport.weapi("/cloudsearch/get/web", params = params)
        if (web.int("code") == 200 && web["result"] is JsonObject) return web
        return transport.eapi("/cloudsearch/pc", params = params)
    }

    suspend fun recommendedPlaylists(limit: Int = 12): List<CollectionRef> =
        transport.weapi("/personalized/playlist") { put("limit", limit.toString()) }
            .requireNeteaseOk("personalized").list("result").mapNotNull { it.toNeteasePlaylist() }

    suspend fun dailyPlaylists(): List<CollectionRef> =
        transport.weapi("/v1/discovery/recommend/resource")
            .requireNeteaseOk("daily playlists").list("recommend").mapNotNull { it.toNeteasePlaylist() }

    suspend fun dailySongs(): Shelf =
        transport.weapi("/v3/discovery/recommend/songs").requireNeteaseOk("daily songs")["data"].toDailyShelf()

    /** 历史日推的可选日期，新的在前；不是会员时没有，不算出错 */
    suspend fun dailyHistoryDates(): List<String> {
        val root = transport.weapi("/discovery/recommend/songs/history/recent")
        if (root.int("code") != 200) return emptyList()
        return root["data"].list("dates").mapNotNull { it.asText() }.filter(DATE::matches).distinct().sortedDescending()
    }

    suspend fun dailyHistory(date: String): Shelf =
        transport.weapi("/discovery/recommend/songs/history/detail") { put("date", date) }.requireNeteaseOk("daily history")["data"].toDailyShelf()

    /** 推荐理由有的单独成表，有的只写在歌上，前者优先 */
    private fun JsonElement?.toDailyShelf(): Shelf {
        val rows = list("dailySongs").ifEmpty { list("songs") }
        val listed = list("recommendReasons").associate { it.long("songId") to it.string("reason") }
        val notes = HashMap<String, String>()
        val songs = rows.mapNotNull { row ->
            row.toNeteaseSong()?.also { song ->
                (listed[row.long("id")] ?: row.string("reason") ?: row.string("recommendReason"))
                    ?.trim()?.takeIf(String::isNotEmpty)?.let { notes[song.key] = it }
            }
        }
        return Shelf(ShelfId.DAILY_SONGS, songs = songs, notes = notes)
    }

    suspend fun newSongs(limit: Int = 12): List<Song> =
        transport.weapi("/personalized/newsong") {
            put("type", "recommend")
            put("limit", limit.toString())
            put("areaId", "0")
        }.requireNeteaseOk("new songs").list("result").mapNotNull { (it["song"] ?: it).toNeteaseSong() }

    suspend fun charts(): List<CollectionRef> =
        transport.weapi("/toplist/detail").requireNeteaseOk("charts").list("list").mapNotNull { item ->
            item.toNeteasePlaylist(CollectionKind.CHART)?.copy(
                highlights = item.list("tracks").mapNotNull { track ->
                    track.string("first")?.let { title -> listOfNotNull(title, track.string("second")).joinToString(" - ") }
                }
            )
        }

    suspend fun playlist(ref: CollectionRef): CollectionDetail {
        val root = transport.api(
            "/v6/playlist/detail",
            mapOf("id" to ref.id, "n" to "100000", "s" to "8")
        ).requireNeteaseOk("playlist")
        val playlist = root["playlist"]
        val embedded = playlist.list("tracks").mapNotNull { it.toNeteaseSong() }
        val ids = playlist.list("trackIds").mapNotNull { it.long("id") }
        // 未登录时 tracks 只带前几首，完整曲目要按 trackIds 再取一次
        val songs = if (ids.size > embedded.size) songsByIds(ids, embedded) else embedded
        return CollectionDetail(
            ref = playlist.toNeteasePlaylist(ref.kind) ?: ref,
            description = playlist.string("description").orEmpty(),
            songs = songs
        )
    }

    private suspend fun songsByIds(ids: List<Long>, known: List<Song>): List<Song> = coroutineScope {
        val found = known.associateBy { it.id }.toMutableMap()
        val missing = ids.filter { it.toString() !in found }
        missing.chunked(DETAIL_CHUNK).chunked(PARALLEL_CHUNKS).forEach { group ->
            group.map { chunk -> async { songDetails(chunk) } }
                .forEach { task -> task.await().forEach { found[it.id] = it } }
        }
        ids.mapNotNull { found[it.toString()] }
    }

    suspend fun songDetails(ids: List<Long>): List<Song> {
        if (ids.isEmpty()) return emptyList()
        return transport.songDetailRows(ids).mapNotNull { it.toNeteaseSong() }
    }

    suspend fun album(ref: CollectionRef): CollectionDetail {
        val root = transport.weapi("/v1/album/${ref.id}").requireNeteaseOk("album")
        val album = root["album"].toNeteaseAlbum() ?: ref
        val songs = root.list("songs").mapNotNull { it.toNeteaseSong() }
            .map { if (it.coverUrl == null) it.copy(coverUrl = album.coverUrl) else it }
        return CollectionDetail(album, root["album"].string("description").orEmpty(), songs)
    }

    suspend fun artist(ref: CollectionRef): CollectionDetail = coroutineScope {
        val songs = async { artistSongs(ref.id, 0) }
        val albums = async { runCatchingApi { artistAlbums(ref.id, 0) } }
        val head = async {
            runCatchingApi { transport.api("/artist/head/info/get", mapOf("id" to ref.id)).path("data", "artist") }
        }
        val info = head.await()
        val shown = info.toNeteaseArtist() ?: ref
        CollectionDetail(
            ref = shown,
            description = info.string("briefDesc").orEmpty(),
            songs = songs.await().songs,
            sections = listOfNotNull(
                albums.await()?.takeIf { it.collections.isNotEmpty() }?.let { page ->
                    val all = CollectionRef(Platform.NETEASE, CollectionKind.CREATOR_ITEMS, ref.id, shown.title)
                    DetailSection(SectionKind.ALBUMS, page.collections, more = all.takeIf { page.hasMore })
                }
            ),
            next = songs.await().cursor
        )
    }

    /** 游标就是已经取过的条数 */
    suspend fun artistSongs(id: String, offset: Int): SearchPage {
        val root = transport.api(
            "/v1/artist/songs",
            mapOf("id" to id, "private_cloud" to "true", "work_type" to "1", "order" to "hot",
                "offset" to offset.toString(), "limit" to ARTIST_SONGS.toString())
        ).requireNeteaseOk("artist songs")
        val rows = root.list("songs")
        return page(offset, rows.size, root.bool("more")).copy(songs = rows.mapNotNull { it.toNeteaseSong() })
    }

    suspend fun artistAlbums(id: String, offset: Int): SearchPage {
        val root = transport.api(
            "/artist/albums/$id", mapOf("limit" to ARTIST_ALBUMS.toString(), "offset" to offset.toString(), "total" to "true")
        ).requireNeteaseOk("artist albums")
        val rows = root.list("hotAlbums")
        return page(offset, rows.size, root.bool("more")).copy(collections = rows.mapNotNull { it.toNeteaseAlbum() })
    }

    private fun page(offset: Int, count: Int, more: Boolean): SearchPage =
        (more && count > 0).let { hasMore -> SearchPage(hasMore = hasMore, cursor = (offset + count).toString().takeIf { hasMore }) }

    suspend fun lyrics(songId: String): NeteaseRawLyrics {
        val root = transport.eapi("/song/lyric/v1") {
            put("id", songId)
            put("cp", "false")
            put("lv", 0)
            put("tv", 1)
            put("rv", 0)
            put("yv", 1)
            put("ytv", 1)
            put("yrv", 0)
        }.requireNeteaseOk("lyrics")
        return NeteaseRawLyrics(
            lrc = root["lrc"].string("lyric"),
            wordByWord = root["yrc"].string("lyric"),
            translation = root["tlyric"].string("lyric"),
            wordTranslation = root["ytlrc"].string("lyric"),
            romanized = root["romalrc"].string("lyric")
        )
    }

    suspend fun resolve(song: Song, quality: AudioQuality): ResolvedStream {
        val root = transport.eapi("/song/enhance/player/url/v1") {
            put("ids", "[${song.id}]")
            put("level", quality.key(Platform.NETEASE))
            put("encodeType", "flac")
        }.requireNeteaseOk("play url")
        val data = root["data"].items().firstOrNull()
        val url = httpsUrl(data.string("url")) ?: throw playbackFailure(data)
        val type = data.string("type")?.lowercase() ?: "mp3"
        val level = data.string("level").orEmpty()
        return ResolvedStream(
            url = url,
            mimeType = neteaseMimeType(type),
            fileExtension = if (type == "mp4") "m4a" else type,
            contentLength = data.long("size") ?: 0L,
            bitrateKbps = ((data.long("br") ?: 0L) / 1000L).toInt(),
            // md5 对应实际文件，同一首歌换了音源也不会误用旧缓存
            cacheKey = "netease-${song.id}-${data.string("md5") ?: level.ifEmpty { quality.name }}",
            isPreview = data["freeTrialInfo"] != null,
            quality = AudioQuality.fromKey(Platform.NETEASE, level) ?: quality.fit(Platform.NETEASE),
            resolvedAtMs = Clock.System.now().toEpochMilliseconds()
        )
    }

    private fun playbackFailure(data: JsonElement?): NeriException {
        val needsPurchase = data["freeTrialPrivilege"].int("cannotListenReason") == 1 || (data.int("fee") ?: 0) > 0
        val kind = when {
            data.int("code") == 404 -> ErrorKind.UNAVAILABLE
            needsPurchase -> ErrorKind.PURCHASE_REQUIRED
            else -> ErrorKind.UNAVAILABLE
        }
        return NeriException(kind, "netease gave no url: code=${data.int("code")} fee=${data.int("fee")}")
    }

    suspend fun profile(): NeteaseProfile? {
        val root = transport.weapi("/w/nuser/account/get").requireNeteaseOk("account")
        val profile = root["profile"] ?: return null
        return NeteaseProfile(
            userId = profile.long("userId") ?: return null,
            nickname = profile.string("nickname").orEmpty(),
            avatarUrl = httpsUrl(profile.string("avatarUrl"))
        )
    }

    suspend fun userPlaylists(userId: Long): List<CollectionRef> =
        transport.weapi("/user/playlist") {
            put("uid", userId.toString())
            put("offset", "0")
            put("limit", "1000")
            put("includeVideo", "true")
        }.requireNeteaseOk("user playlists").list("playlist").mapNotNull { it.toNeteasePlaylist() }

    suspend fun setLiked(songId: String, liked: Boolean, pinned: Any? = null) {
        val answer = transport.weapi("/radio/like", pinned) {
            put("alg", "itembased")
            put("trackId", songId)
            put("like", liked)
            put("time", "3")
        }
        // 在别的设备上已经点过了，也算点好了
        if (liked && answer.int("code") == ALREADY_LIKED) return
        answer.requireNeteaseDone("like")
    }

    private companion object {
        const val PAGE_SIZE = 30
        const val ALREADY_LIKED = 502
        const val DETAIL_CHUNK = 500
        const val PARALLEL_CHUNKS = 3
        const val ARTIST_SONGS = 50
        const val ARTIST_ALBUMS = 30
        val DATE = Regex("""\d{4}-\d{2}-\d{2}""")
    }
}

private fun neteaseMimeType(type: String): String = when (type) {
    "flac" -> "audio/flac"
    "m4a", "mp4", "aac" -> "audio/mp4"
    else -> "audio/mpeg"
}

/** 平台给的原始条目，查不到的歌不在里面 */
internal suspend fun NeteaseTransport.songDetailRows(ids: List<Long>): List<JsonElement> =
    weapi("/v3/song/detail") {
        put("c", ids.joinToString(",", "[", "]") { """{"id":$it}""" })
        put("ids", ids.joinToString(",", "[", "]"))
    }.requireNeteaseOk("song detail").list("songs")

/** 附加信息取不到时不影响主体内容，取消仍然照常向上传 */
internal suspend fun <T : Any> runCatchingApi(block: suspend () -> T?): T? = try {
    block()
} catch (cancelled: kotlinx.coroutines.CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}
