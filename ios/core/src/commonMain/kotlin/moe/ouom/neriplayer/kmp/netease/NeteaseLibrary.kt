package moe.ouom.neriplayer.kmp.netease

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.kmp.model.CollectionDetail
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.asText
import moe.ouom.neriplayer.kmp.net.bool
import moe.ouom.neriplayer.kmp.net.get
import moe.ouom.neriplayer.kmp.net.httpsUrl
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.list
import moe.ouom.neriplayer.kmp.net.long
import moe.ouom.neriplayer.kmp.net.path
import moe.ouom.neriplayer.kmp.net.string
import moe.ouom.neriplayer.platform.netease.api.request.NETEASE_PLAYLIST_ALREADY_SUBSCRIBED_CODE
import moe.ouom.neriplayer.platform.netease.api.request.buildNeteasePlaylistSubscriptionParams
import moe.ouom.neriplayer.platform.netease.api.request.neteasePlaylistSubscriptionPath
import moe.ouom.neriplayer.platform.netease.recommend.NeteaseRoamingMode

/** 写入接口的原始答复，要按状态码决定重试还是放弃 */
internal class NeteaseAnswer(val code: Int, val message: String?)

/** 一页名单。[answered] 是平台给的原样，认不出来的也在里面 */
internal class NeteasePage<T>(val items: List<T>, private val answered: List<JsonElement>, val hasMore: Boolean) {
    /** 平台给了几条，下一页从它后面接着读 */
    val rows: Int get() = answered.size

    /** 平台不理会从哪里开始，又给了同一页。只看有没有新的不行：剩下的可能都认不出来，后面还有 */
    fun repeats(earlier: NeteasePage<T>?): Boolean = earlier != null && answered == earlier.answered
}

/** 登录后才有的内容：收藏的专辑、关注的歌手、云盘，以及私人漫游和雷达歌单 */
internal class NeteaseLibrary(private val transport: NeteaseTransport) {
    /** 要翻好几页的都得说明是哪一次登录，[pinned] 之后换过账号时直接失败，免得把两个人的拼在一起。下同 */
    suspend fun savedAlbums(userId: Long, pinned: Any): List<CollectionRef> = all(MAX_LISTED, { it.key }) { savedAlbums(userId, it, 1000, pinned) }

    /** 从头读到最后一页，翻页时重上的只留一份。平台一直说还有下一页，或者翻来翻去都是同一页时也会停下 */
    private suspend fun <T> all(limit: Int, key: (T) -> String, load: suspend (offset: Int) -> NeteasePage<T>): List<T> {
        val items = LinkedHashMap<String, T>()
        var offset = 0
        var page: NeteasePage<T>? = null
        do {
            val earlier = page
            page = load(offset)
            for (item in page.items) items.getOrPut(key(item)) { item }
            offset += page.rows
        } while (page.hasMore && page.rows > 0 && !page.repeats(earlier) && offset < limit)
        return items.values.toList()
    }

    /** 接口不说还有没有下一页，读到空的一页为止 */
    suspend fun savedAlbums(userId: Long, offset: Int, limit: Int, pinned: Any? = null): NeteasePage<CollectionRef> {
        val rows = transport.eapi("/mine/rn/resource/list", host = "interface3", pinned) {
            put("userId", userId.toString())
            put("offset", offset.toString())
            put("limit", limit.toString())
            put("pageType", "3")
            put("needRcmd", "0")
            put("isVistor", "false")
            put("includeStarPodcast", "true")
        }.requireNeteaseOk("saved albums").path("data", "mainCollectInfo", "mineAllTabDto").list("dataList")
        val albums = rows.mapNotNull { item ->
            val info = item["dataInfo"]
            info["data"].toNeteaseAlbum()?.let { album -> album.copy(coverUrl = httpsUrl(info.string("picUrl")) ?: album.coverUrl) }
        }
        return NeteasePage(albums, rows, hasMore = rows.isNotEmpty())
    }

    suspend fun followedArtists(pinned: Any): List<CollectionRef> = all(MAX_LISTED, { it.key }) { followedArtists(it, 100, pinned) }

    suspend fun followedArtists(offset: Int, limit: Int, pinned: Any? = null): NeteasePage<CollectionRef> {
        val root = transport.weapi("/artist/sublist", pinned) {
            put("limit", limit)
            put("offset", offset)
            put("total", true)
        }.requireNeteaseOk("followed artists")
        val rows = root.list("data")
        return NeteasePage(rows.mapNotNull { it.toNeteaseArtist() }, rows, root.bool("hasMore"))
    }

    /** 收藏的别人的歌单。接口把自己建的也放在一起，要挑出来 */
    suspend fun savedPlaylists(userId: Long, offset: Int, limit: Int): NeteasePage<CollectionRef> {
        val root = transport.weapi("/user/playlist") {
            put("uid", userId.toString())
            put("offset", offset.toString())
            put("limit", limit.toString())
        }.requireNeteaseOk("saved playlists")
        if (root["playlist"] !is JsonArray) throw NeriException(ErrorKind.BAD_RESPONSE, "no list of playlists")
        val rows = root.list("playlist")
        return NeteasePage(rows.filter { it["creator"].long("userId") != userId }.mapNotNull { it.toNeteasePlaylist() }, rows, root.bool("more"))
    }

    /**
     * 在 [session] 那个账号里收藏或取消收藏一张歌单。[checkToken] 只有收藏时要，取不到就不带。
     *
     * 都准备好以后再问一次 [isWanted]，不要了就不发，返回 false
     */
    suspend fun setSubscribed(playlistId: Long, subscribed: Boolean, session: Any, checkToken: String?, isWanted: suspend () -> Boolean): Boolean {
        val token = checkToken?.takeIf { subscribed && it.isNotBlank() }
        val answer = transport.asWebPlayer(neteasePlaylistSubscriptionPath(subscribed), session, token) { csrf ->
            if (isWanted()) buildNeteasePlaylistSubscriptionParams(playlistId, csrf, token) else null
        } ?: return false
        if (answer.int("code") == null) throw NeriException(ErrorKind.BAD_RESPONSE, "netease subscribe: no code")
        // 本来就收藏着，也算收藏好了
        if (subscribed && answer.int("code") == NETEASE_PLAYLIST_ALREADY_SUBSCRIBED_CODE) return true
        answer.requireNeteaseOk("subscribe")
        return true
    }

    suspend fun cloudDrive(ref: CollectionRef, pinned: Any): CollectionDetail {
        val songs = all(MAX_CLOUD_SONGS, Song::key) { cloudSongs(it, pinned) }
        return CollectionDetail(ref.copy(trackCount = songs.size, coverUrl = songs.firstNotNullOfOrNull { it.coverUrl }), songs = songs)
    }

    suspend fun cloudSongs(offset: Int, pinned: Any? = null): NeteasePage<Song> {
        val root = transport.weapi("/v1/cloud/get", pinned) {
            put("offset", offset)
            put("limit", CLOUD_PAGE)
        }.requireNeteaseOk("cloud drive")
        val rows = root.list("data")
        // 有时不说还有没有下一页，只给总数
        val hasMore = if (root.string("hasMore") != null) root.bool("hasMore") else offset + rows.size < (root.int("count") ?: 0)
        return NeteasePage(rows.mapNotNull { it.toCloudSong() }, rows, hasMore)
    }

    /** 没匹配到曲库的上传文件，歌曲信息是空的，只能用上传时读到的标签 */
    private fun JsonElement.toCloudSong(): Song? {
        val matched = this["simpleSong"].toNeteaseSong()
        val id = long("songId")?.takeIf { it > 0 }?.toString() ?: matched?.id ?: return null
        val title = matched?.title ?: string("songName") ?: string("fileName")?.substringBeforeLast('.') ?: return null
        return (matched ?: Song(Platform.NETEASE, id, title, "")).let { song ->
            song.copy(
                id = id,
                artist = song.artist.ifBlank { string("artist").orEmpty() },
                album = song.album.ifBlank { string("album").orEmpty() },
                durationMs = song.durationMs.takeIf { it > 0 } ?: this["simpleSong"].long("dt")?.takeIf { it > 0 } ?: long("duration")?.takeIf { it > 0 } ?: 0L
            )
        }
    }

    /** 一次最多回三首，要连着请求几次才够一批 */
    suspend fun roaming(mode: NeteaseRoamingMode): List<Song> =
        transport.eapi("/v1/radio/get") {
            put("mode", mode.mode)
            mode.subMode?.let { put("subMode", it) }
            put("limit", "3")
        }.requireNeteaseOk("roaming").list("data").mapNotNull { it.toNeteaseSong() }

    /** 心动模式的一页推荐；[likedPlaylist] 必须是这个账号真正的红心歌单 */
    suspend fun heartbeat(seed: String, likedPlaylist: String): List<Song> {
        val root = transport.eapi("/playmode/intelligence/list") {
            put("songId", seed)
            put("type", "fromPlayOne")
            put("playlistId", likedPlaylist)
            put("startMusicId", seed)
            put("count", "10")
        }.requireNeteaseOk("heartbeat")
        val rows = root.list("data").ifEmpty { root["data"].list("songs") }
        // 歌通常包在 songInfo 里，也见过直接给歌的
        return rows.mapNotNull { row -> (row["songInfo"] ?: row).toNeteaseSong() }
    }

    /** 账号的“我喜欢的音乐”歌单编号 */
    suspend fun likedPlaylistId(userId: Long, pinned: Any? = null): String? =
        transport.weapi("/user/playlist", pinned) {
            put("uid", userId.toString())
            put("offset", "0")
            put("limit", "1000")
        }.requireNeteaseOk("liked playlist").list("playlist")
            .firstOrNull { it.int("specialType") == 5 && it["creator"].long("userId") == userId }.string("id")

    /** 红心歌曲的编号，新的在前 */
    suspend fun likedIds(userId: Long, pinned: Any? = null): List<Long> {
        val root = transport.weapi("/song/like/get", pinned) { put("uid", userId.toString()) }.requireNeteaseOk("liked ids")
        if (root["ids"] !is JsonArray) throw NeriException(ErrorKind.BAD_RESPONSE, "liked ids missing")
        // 少读出一首，同步时就会当成用户取消了它
        return root.list("ids").map { it.asText()?.toLongOrNull() ?: throw NeriException(ErrorKind.BAD_RESPONSE, "liked ids are incomplete") }
    }

    suspend fun ownPlaylists(userId: Long): List<CollectionRef> =
        transport.weapi("/user/playlist") {
            put("uid", userId.toString())
            put("offset", "0")
            put("limit", "1000")
        }.requireNeteaseOk("own playlists").list("playlist")
            .filter { it["creator"].long("userId") == userId && it.int("specialType") != 5 }.mapNotNull { it.toNeteasePlaylist() }

    /** 自己的歌单，“我喜欢的音乐”也在里面，后面跟着它是不是 */
    suspend fun editablePlaylists(userId: Long): List<Pair<CollectionRef, Boolean>> =
        transport.weapi("/user/playlist") {
            put("uid", userId.toString())
            put("offset", "0")
            put("limit", "1000")
        }.requireNeteaseOk("own playlists").list("playlist").filter { it["creator"].long("userId") == userId }
            .mapNotNull { row -> row.toNeteasePlaylist()?.let { it to (row.int("specialType") == 5) } }

    /** 读不出来时抛出，不能当作歌单是空的 */
    suspend fun wholeTrackIds(playlistId: String): List<Long> {
        val playlist = transport.api("/v6/playlist/detail", mapOf("id" to playlistId, "n" to "0", "s" to "0")).requireNeteaseOk("playlist tracks")["playlist"]
        val ids = playlist.list("trackIds").mapNotNull { it.long("id") }
        if (playlist !is JsonObject || (ids.isEmpty() && (playlist.int("trackCount") ?: 0) > 0)) {
            throw NeriException(ErrorKind.BAD_RESPONSE, "the playlist $playlistId could not be read")
        }
        return ids
    }

    suspend fun trackIds(playlistId: String): List<Long> =
        transport.api("/v6/playlist/detail", mapOf("id" to playlistId, "n" to "0", "s" to "0"))
            .requireNeteaseOk("playlist tracks")["playlist"].list("trackIds").mapNotNull { it.long("id") }

    suspend fun addTracks(playlistId: String, ids: List<Long>, pinned: Any? = null): NeteaseAnswer = answer { changeTracks("add", playlistId, ids, pinned) }

    suspend fun removeTracks(playlistId: String, ids: List<Long>, pinned: Any?) {
        changeTracks("del", playlistId, ids, pinned).requireNeteaseDone("remove songs")
    }

    private suspend fun changeTracks(change: String, playlistId: String, ids: List<Long>, pinned: Any?): JsonObject =
        transport.weapi("/playlist/manipulate/tracks", pinned) {
            put("op", change)
            put("pid", playlistId)
            put("id", playlistId)
            put("tracks", ids.joinToString(","))
            put("trackIds", ids.joinToString(",", "[", "]"))
            put("imme", "true")
        }

    /** 只有自己看得到的新歌单，返回编号 */
    suspend fun createPlaylist(name: String, pinned: Any?): Long =
        transport.weapi("/playlist/create", pinned) {
            put("name", name)
            put("privacy", "10")
            put("type", "NORMAL")
        }.requireNeteaseOk("create playlist").long("id") ?: throw NeriException(ErrorKind.BAD_RESPONSE, "netease did not say which playlist was created")

    suspend fun like(id: Long, pinned: Any? = null): NeteaseAnswer = answer {
        transport.weapi("/radio/like", pinned) {
            put("alg", "itembased")
            put("trackId", id.toString())
            put("like", true)
            put("time", "3")
        }
    }

    /** 网络不通时按没有答复处理，由批量规则决定要不要再试 */
    private suspend fun answer(request: suspend () -> JsonObject): NeteaseAnswer = try {
        request().let { NeteaseAnswer(it.int("code") ?: -1, it.string("message") ?: it.string("msg")) }
    } catch (error: NeriException) {
        NeteaseAnswer(if (error.kind == ErrorKind.LOGIN_REQUIRED) 301 else -1, error.message)
    }

    /** 雷达歌单的编号是固定的，名字和封面随账号每天变 */
    suspend fun radarPlaylists(): List<CollectionRef> = coroutineScope {
        RADARS.map { id ->
            async {
                runCatchingApi {
                    transport.api("/v6/playlist/detail", mapOf("id" to id, "n" to "0", "s" to "0"))["playlist"].toNeteasePlaylist()
                }
            }
        }.awaitAll().filterNotNull()
    }

    suspend fun selectedPlaylists(): List<CollectionRef> =
        transport.api("/playlist/highquality/list", mapOf("cat" to "全部", "limit" to "20", "lasttime" to "0", "total" to "true"))
            .requireNeteaseOk("selected playlists").list("playlists").mapNotNull { it.toNeteasePlaylist() }

    companion object {
        val SOARING = CollectionRef(Platform.NETEASE, CollectionKind.CHART, "19723756", "飙升榜")
        val HOT = CollectionRef(Platform.NETEASE, CollectionKind.CHART, "3778678", "热歌榜")
        val NEW = CollectionRef(Platform.NETEASE, CollectionKind.CHART, "3779629", "新歌榜")
        val PRIVATE_RADAR = CollectionRef(Platform.NETEASE, CollectionKind.PLAYLIST, "3136952023", "私人雷达")
        private val RADARS = listOf("5320167908", "5362359247", "5300458264", "5327906368", "5341776086")
        private const val CLOUD_PAGE = 200
        private const val MAX_CLOUD_SONGS = 20_000
        private const val MAX_LISTED = 10_000
    }
}
