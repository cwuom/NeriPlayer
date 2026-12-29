package moe.ouom.neriplayer.data.local.playlist.sourcesync

import java.io.IOException
import java.net.SocketTimeoutException
import moe.ouom.neriplayer.data.local.playlist.sourcesync.Reply.Ends
import moe.ouom.neriplayer.platform.bilibili.api.auth.BiliCookieSource
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.auth.BiliCookieRepository
import moe.ouom.neriplayer.platform.bilibili.favorite.BiliFavoriteFolderSourceFetcher
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.auth.NeteaseCookieRepository
import moe.ouom.neriplayer.platform.netease.playlist.NeteasePlaylistSourceFetcher
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.mockito.Mockito.mock
import org.mockito.Mockito.withSettings
import org.mockito.stubbing.Answer

/** 一轮里每一遍读占这么多个位置：前面是各页，后面是编号和合集 */
internal const val POSITIONS_PER_PHASE = 100
private const val IDS_POSITION = 50
private const val SEASON_POSITION = 60

/** 一个来源里真实的内容。一轮里可能变一次，排在 [changesAt] 之前的请求看到 [before]，之后的看到 [after] */
internal class SimulatedContent<T>(initial: List<T> = emptyList()) {
    @Volatile
    var before: List<T> = initial

    @Volatile
    var after: List<T> = initial

    @Volatile
    var changesAt = 0

    fun at(position: Int): List<T> = if (position < changesAt) before else after
}

internal enum class BiliLook { PLAYABLE, MARKED_INVALID, HIDDEN, COLLECTION }

internal data class BiliEntry(val id: Long, val look: BiliLook = BiliLook.PLAYABLE) {
    val type: Int get() = if (look == BiliLook.COLLECTION) 21 else 2
    val bvid: String get() = if (look == BiliLook.COLLECTION) "" else "BV$id"

    fun json(): JSONObject = JSONObject().put("type", type).put("id", id).put("duration", 200).put("bvid", bvid)
        .put("title", if (look == BiliLook.MARKED_INVALID) "已失效视频" else "Video $id").put("cover", "").put("fav_time", 1_700_000_000)
        .put("upper", JSONObject().put("mid", 7).put("name", "UP"))
}

/** 合集里的一个视频 */
internal fun archiveJson(id: Long): JSONObject = JSONObject().put("aid", id).put("bvid", "BV$id").put("title", "Video $id").put("pic", "")
    .put("duration", 200).put("stat", JSONObject().put("view", 9))

/** 网易云的一首歌的详情 */
internal fun songJson(id: Long): JSONObject = JSONObject().put("id", id).put("name", "Song $id").put("dt", 1_000)
    .put("ar", JSONArray().put(JSONObject().put("id", 1).put("name", "Artist"))).put("al", JSONObject().put("id", 2).put("name", "Album"))

/** B 站的几个收藏夹和里面收藏的合集，按真实接口的样子回答，由真正的客户端来读 */
internal class SimulatedBilibili(private val plan: FaultPlan, private val log: AnswerLog) {
    val folders = listOf(60L, 61L).associateWith { SimulatedContent<BiliEntry>() }
    val seasons = listOf(9_000L, 9_001L).associateWith { SimulatedContent(listOf(1_001L, 1_002L, 1_003L)) }

    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url
        val reply = when (url.encodedPath) {
            "/x/v3/fav/resource/list" -> page(url.number("media_id"), url.number("pn").toInt())
            "/x/v3/fav/resource/ids" -> ids(url.number("media_id"))
            "/x/polymer/web-space/seasons_archives_list" -> archives(url.number("season_id"), url.number("page_num").toInt())
            "/x/web-interface/nav" -> Reply("""{"code":0,"data":{"wbi_img":{"img_url":"$WBI_KEY","sub_url":"$WBI_KEY"}}}""")
            else -> error("Unexpected request: $url")
        }
        if (reply.httpCode == 0) throw SocketTimeoutException("timeout")
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(reply.httpCode).message("answer")
            .body(reply.body.toResponseBody("application/json".toMediaType())).build()
    }.build()

    fun fetcher(clock: () -> Long) = BiliFavoriteFolderSourceFetcher(
        client = BiliClient(BiliCookieSource { COOKIES }, http),
        cookieRepo = stub<BiliCookieRepository>(Answer { call -> COOKIES.takeIf { call.method.name == "getCookiesOnce" } }),
        clock = clock
    )

    fun close() = http.dispatcher.executorService.shutdown()

    private fun HttpUrl.number(name: String): Long = checkNotNull(queryParameter(name)).toLong()

    private fun page(folder: Long, number: Int): Reply = answer(AnswerKind.FOLDER_PAGE, folder, number, position = number) { position ->
        val entries = folders.getValue(folder).at(position)
        val slice = entries.drop((number - 1) * FOLDER_PAGE_SIZE).take(FOLDER_PAGE_SIZE)
        val info = JSONObject().put("id", folder).put("fid", folder / 10).put("mid", 42).put("title", "Folder $folder").put("cover", "")
            .put("type", 11).put("state", 0).put("upper", JSONObject().put("mid", 42).put("name", "Me"))
            // 超出末页时平台给的总数也是 0
            .put("media_count", if (slice.isEmpty()) 0 else entries.size)
        val shown = slice.filter { it.look != BiliLook.HIDDEN }.map { it.json() }
        JSONObject().put("info", info).put("medias", if (slice.isEmpty()) JSONObject.NULL else JSONArray(shown))
            .put("has_more", number * FOLDER_PAGE_SIZE < entries.size)
    }

    private fun ids(folder: Long): Reply = answer(AnswerKind.FOLDER_IDS, folder, 1, IDS_POSITION) { position ->
        JSONArray(folders.getValue(folder).at(position).map { JSONObject().put("id", it.id).put("type", it.type).put("bvid", it.bvid) })
    }

    private fun archives(season: Long, number: Int): Reply = answer(AnswerKind.SEASON_PAGE, season, number, SEASON_POSITION + number) { position ->
        val videos = seasons[season]?.at(position) ?: return@answer null
        val shown = videos.drop((number - 1) * SEASON_PAGE_SIZE).take(SEASON_PAGE_SIZE).map(::archiveJson)
        JSONObject().put("archives", JSONArray(shown))
            .put("meta", JSONObject().put("season_id", season).put("mid", 7).put("name", "Collection").put("cover", "").put("total", videos.size))
            .put("page", JSONObject().put("page_num", number).put("page_size", SEASON_PAGE_SIZE).put("total", videos.size))
    }

    private fun answer(kind: AnswerKind, owner: Long, page: Int, position: Int, content: (Int) -> Any?): Reply {
        val reading = log.asking(kind, owner, page)
        val data = content(reading.phase * POSITIONS_PER_PHASE + position)
        val healthy = JSONObject().put("code", if (data == null) -404 else 0).put("data", data)
        val reply = plan.reply("$kind $owner $page in ${reading.sourceKey}", reading.phase, REFUSALS, healthy)
        log.answered(reading, LoggedAnswer(kind, owner, page, reply))
        return reply
    }

    companion object {
        private const val FOLDER_PAGE_SIZE = 20
        private const val SEASON_PAGE_SIZE = 30
        private const val WBI_KEY = "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png"
        private val COOKIES = mapOf("SESSDATA" to "session", "DedeUserID" to "42")

        val REFUSALS = listOf(
            Reply("slow down", httpCode = 429, ends = Ends.PLATFORM),
            Reply("<html>risk control</html>", httpCode = 412, ends = Ends.PLATFORM),
            Reply("""{"code":-352,"message":"risk control"}""", ends = Ends.PLATFORM),
            Reply("""{"code":-101,"message":"账号未登录"}""", ends = Ends.PLATFORM),
            Reply("""{"code":-403,"message":"访问权限不足"}""", ends = Ends.SOURCE)
        ) + brokenReplies("""{"code":0,"data":{}}""", """{"code":-500,"message":"服务器错误"}""", """{"code":-404,"message":"啥都木有"}""")
    }
}

/** 几个网易云歌单，歌单详情一次给出全部编号，歌曲详情要另外问 */
internal class SimulatedNetease(private val plan: FaultPlan, private val log: AnswerLog) {
    val playlists = listOf(50L, 51L).associateWith { SimulatedContent<Long>() }

    fun fetcher(clock: () -> Long) = NeteasePlaylistSourceFetcher(
        client = stub<NeteaseClient>(Answer { call ->
            when (call.method.name) {
                "getPlaylistDetailCancellable" -> playlist(call.getArgument(0))
                "getSongDetailCancellable" -> songs(call.getArgument(0))
                else -> null
            }
        }),
        cookieRepo = stub<NeteaseCookieRepository>(Answer { call ->
            when (call.method.name) {
                "getCookiesOnce" -> COOKIES
                "withCurrentCookies" -> {
                    val action: (Map<String, String>) -> Any? = call.getArgument(0)
                    action(COOKIES)
                }
                else -> null
            }
        }),
        clock = clock
    )

    private fun playlist(id: Long): String = answer(AnswerKind.PLAYLIST, id) { position ->
        val songs = playlists.getValue(id).at(position)
        JSONObject().put("playlist", JSONObject().put("id", id).put("name", "Mix $id").put("coverImgUrl", "").put("status", 0)
            .put("trackCount", songs.size)
            .put("trackIds", JSONArray(songs.map { JSONObject().put("id", it).put("v", 1).put("t", 0) }))
            .put("tracks", JSONArray(songs.filterNot(::isDelisted).take(SHOWN_WITH_DETAILS).map(::songJson))))
    }

    private fun songs(ids: List<Long>): String = answer(AnswerKind.SONGS, owner = 0L) {
        JSONObject().put("songs", JSONArray(ids.filterNot(::isDelisted).map(::songJson)))
    }

    private fun answer(kind: AnswerKind, owner: Long, content: (Int) -> JSONObject): String {
        val reading = log.asking(kind, owner, page = 1)
        val healthy = content(reading.phase * POSITIONS_PER_PHASE + 1).put("code", 200)
        val reply = plan.reply("$kind $owner 1 in ${reading.sourceKey}", reading.phase, REFUSALS, healthy)
        log.answered(reading, LoggedAnswer(kind, owner, 1, reply))
        if (reply.httpCode == 0) throw SocketTimeoutException("timeout")
        if (reply.httpCode != 200) throw IOException("HTTP ${reply.httpCode}: ${reply.body}")
        return reply.body
    }

    companion object {
        private const val SHOWN_WITH_DETAILS = 10
        private val COOKIES = mapOf("MUSIC_U" to "token")

        val REFUSALS = listOf(
            Reply("slow down", httpCode = 429, ends = Ends.PLATFORM),
            Reply("""{"code":405,"message":"slow down"}""", ends = Ends.PLATFORM),
            Reply("""{"code":-462,"message":"risk control"}""", ends = Ends.PLATFORM),
            Reply("""{"code":301,"message":"login"}""", ends = Ends.SOURCE)
        ) + brokenReplies("""{"code":200}""", """{"code":500}""", """{"code":404}""")
    }
}

/** 答了话却没给内容，或者根本没连上；都不是在赶人走，别的请求照常可以发 */
private fun brokenReplies(vararg bodies: String): List<Reply> =
    bodies.map { Reply(it) } + Reply("<html>busy</html>") + Reply("bad gateway", httpCode = 502) + Reply("", httpCode = 0)

/** 下架的歌一直留在歌单里，只是拿不到详情 */
internal fun isDelisted(id: Long): Boolean = id % 7L == 0L

/** 不留调用记录，跑几千轮也不会越来越慢 */
private inline fun <reified T : Any> stub(answer: Answer<Any?>): T =
    mock(T::class.java, withSettings().stubOnly().defaultAnswer(answer))
