package moe.ouom.neriplayer.data.local.playlist.sourcesync

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import moe.ouom.neriplayer.platform.bilibili.api.auth.BiliCookieSource
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.auth.BiliCookieRepository
import moe.ouom.neriplayer.platform.bilibili.favorite.BiliFavoriteFolderSourceFetcher
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.auth.NeteaseCookieRepository
import moe.ouom.neriplayer.platform.netease.playlist.NeteasePlaylistSourceFetcher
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

/** 每一百个回答里有几个是错的 */
private const val FAULT_PERCENT = 20

/** 一次回答最多错一处。怎么错只由种子、轮次和是哪个请求决定，同时发出的几页谁先到都一样 */
internal class FaultPlan(private val seed: Int) {
    @Volatile
    var round = 0

    /** 平台恢复正常，不再出错 */
    @Volatile
    var healthy = false

    fun random(request: String): Random = Random("$seed/$round/$request".hashCode())

    fun <F> pick(faults: List<F>, random: Random): F? =
        if (healthy || random.nextInt(100) >= FAULT_PERCENT) null else faults.random(random)
}

/** 一个来源里真实的内容。一轮里可能变一次，排在 [changesAt] 之前的请求看到 [before]，之后的看到 [after] */
internal class SimulatedContent<T>(initial: List<T>) {
    @Volatile
    var before: List<T> = initial

    @Volatile
    var after: List<T> = initial

    @Volatile
    var changesAt = 0

    fun at(position: Int): List<T> = if (position < changesAt) before else after
}

internal enum class BiliLook { PLAYABLE, MARKED_INVALID, HIDDEN, COLLECTION }

internal data class BiliEntry(val id: Long, val look: BiliLook = BiliLook.PLAYABLE)

/** 一个 B 站收藏夹，按真实接口的样子分页，由真正的客户端来读 */
internal class SimulatedBilibili(private val plan: FaultPlan) {
    private enum class PageFault {
        TOTAL_BIGGER, TOTAL_SMALLER, TOTAL_ZERO, MORE_FLIPPED, EMPTY_PAGE, OTHER_PAGE, OTHER_FOLDER, ENTRY_WITHOUT_ID, ENTRY_NULL, REFUSED
    }

    private enum class IdsFault { PARTIAL, ENTRY_WITHOUT_ID, ENTRY_NULL, REFUSED }
    private enum class ArchiveFault { TOTAL_BIGGER, TOTAL_SMALLER, EMPTY, ENTRY_WITHOUT_ID, ENTRY_NULL, REFUSED }

    val folder = SimulatedContent<BiliEntry>(emptyList())

    /** 收藏夹里那个合集的视频，只在两轮之间变 */
    @Volatile
    var archives: List<Long> = listOf(1_001L, 1_002L, 1_003L)

    /** 这一轮第一遍读时一口咬定只有前面这些，前后一致，看不出错 */
    @Volatile
    private var shortened = false

    /** 两遍都给同一份错的谁也分辨不了，所以一轮里只有一次看不出错的回答 */
    @Volatile
    private var idsLeftOut = false

    private val reads = AtomicInteger()
    private val idLookups = AtomicInteger()
    private val archiveReads = AtomicInteger()

    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url
        val reply = when (url.encodedPath) {
            "/x/v3/fav/resource/list" -> page(checkNotNull(url.queryParameter("pn")).toInt())
            "/x/v3/fav/resource/ids" -> ids()
            "/x/polymer/web-space/seasons_archives_list" -> archives()
            "/x/web-interface/nav" -> Reply("""{"code":0,"data":{"wbi_img":{"img_url":"$WBI_KEY","sub_url":"$WBI_KEY"}}}""")
            else -> error("Unexpected request: $url")
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(reply.code).message("answer")
            .body(reply.body.toResponseBody("application/json".toMediaType())).build()
    }.build()

    fun fetcher(clock: () -> Long) = BiliFavoriteFolderSourceFetcher(
        client = BiliClient(BiliCookieSource { COOKIES }, http),
        cookieRepo = stub<BiliCookieRepository>(Answer { call -> COOKIES.takeIf { call.method.name == "getCookiesOnce" } }),
        clock = clock
    )

    fun startRound(shortened: Boolean) {
        this.shortened = shortened
        idsLeftOut = shortened
        listOf(reads, idLookups, archiveReads).forEach { it.set(0) }
    }

    fun close() = http.dispatcher.executorService.shutdown()

    private fun page(number: Int): Reply {
        if (number == 1) reads.incrementAndGet()
        val read = reads.get()
        val random = plan.random("bili page $read $number")
        val fault = plan.pick(PageFault.entries, random)
        if (fault == PageFault.REFUSED) return refuse(random)
        val entries = folder.at(positionOfPage(read, number)).let { if (shortened && read == 1) it.take(PAGE_SIZE) else it }
        val shownPage = if (fault != PageFault.OTHER_PAGE) number else if (number == 1) 2 else number - 1
        val slice = entries.drop((shownPage - 1) * PAGE_SIZE).take(PAGE_SIZE)
        val medias = slice.filter { it.look != BiliLook.HIDDEN }.mapTo(ArrayList<Any>()) { it.json() }
        when (fault) {
            PageFault.EMPTY_PAGE -> medias.clear()
            PageFault.ENTRY_WITHOUT_ID -> medias.damageOne(random, JSONObject().put("type", 2).put("title", "?"))
            PageFault.ENTRY_NULL -> medias.damageOne(random, JSONObject.NULL)
            else -> Unit
        }
        // 超出末页时平台给的总数也是 0
        val total = if (slice.isEmpty()) 0 else entries.size
        val shownTotal = when (fault) {
            PageFault.TOTAL_BIGGER -> total + random.nextInt(1, 21)
            PageFault.TOTAL_SMALLER -> random.nextInt(maxOf(total, 1))
            PageFault.TOTAL_ZERO -> 0
            else -> total
        }
        val more = number * PAGE_SIZE < entries.size
        val info = JSONObject().put("id", if (fault == PageFault.OTHER_FOLDER) FOLDER + 1 else FOLDER).put("media_count", shownTotal)
        return answer(
            JSONObject().put("info", info).put("has_more", more != (fault == PageFault.MORE_FLIPPED))
                .put("medias", if (slice.isEmpty()) JSONObject.NULL else JSONArray(medias))
        )
    }

    private fun ids(): Reply {
        val lookup = idLookups.incrementAndGet()
        val random = plan.random("bili ids $lookup")
        val fault = plan.pick(if (idsLeftOut) IdsFault.entries - IdsFault.PARTIAL else IdsFault.entries, random)
        if (fault == IdsFault.REFUSED) return refuse(random)
        val named = folder.at(positionOfPage(reads.get(), PAGES_LIMIT + lookup))
            .mapTo(ArrayList<Any>()) { JSONObject().put("type", it.type).put("id", it.id) }
        when (fault) {
            IdsFault.PARTIAL -> {
                idsLeftOut = true
                named.retainAll { random.nextBoolean() }
            }
            IdsFault.ENTRY_WITHOUT_ID -> named.damageOne(random, JSONObject().put("type", 2))
            IdsFault.ENTRY_NULL -> named.damageOne(random, JSONObject.NULL)
            else -> Unit
        }
        return answer(JSONArray(named))
    }

    private fun archives(): Reply {
        val read = archiveReads.incrementAndGet()
        val random = plan.random("bili archives $read")
        val fault = plan.pick(ArchiveFault.entries, random)
        if (fault == ArchiveFault.REFUSED) return refuse(random)
        val listed = if (shortened && reads.get() == 1) archives.take(archives.size / 2) else archives
        val shown = listed.mapTo(ArrayList<Any>()) { JSONObject().put("aid", it).put("bvid", "BV$it").put("title", "Video $it").put("duration", 200) }
        val total = when (fault) {
            ArchiveFault.TOTAL_BIGGER -> listed.size + random.nextInt(1, 10)
            ArchiveFault.TOTAL_SMALLER -> random.nextInt(maxOf(listed.size, 1))
            else -> listed.size
        }
        when (fault) {
            ArchiveFault.EMPTY -> shown.clear()
            ArchiveFault.ENTRY_WITHOUT_ID -> shown.damageOne(random, JSONObject().put("title", "?"))
            ArchiveFault.ENTRY_NULL -> shown.damageOne(random, JSONObject.NULL)
            else -> Unit
        }
        return answer(JSONObject().put("meta", JSONObject().put("total", total)).put("archives", JSONArray(shown)))
    }

    private fun answer(data: Any) = Reply(JSONObject().put("code", 0).put("data", data).toString())

    private fun refuse(random: Random): Reply = when (random.nextInt(5)) {
        0 -> Reply("slow down", code = 429)
        1 -> Reply("<html>risk control</html>", code = 412)
        2 -> Reply("""{"code":-352,"message":"risk control"}""")
        3 -> Reply("""{"code":0,"data":{}}""")
        else -> throw SocketTimeoutException("timeout")
    }

    private val BiliEntry.type: Int get() = if (look == BiliLook.COLLECTION) 21 else 2

    private fun BiliEntry.json(): JSONObject = JSONObject().put("type", type).put("id", id).put("duration", 200)
        .put("bvid", if (look == BiliLook.COLLECTION) "" else "BV$id")
        .put("title", if (look == BiliLook.MARKED_INVALID) "已失效视频" else "Video $id")
        .put("upper", JSONObject().put("mid", 7).put("name", "UP"))

    private class Reply(val body: String, val code: Int = 200)

    companion object {
        const val FOLDER = 60L
        const val PAGES_LIMIT = 50
        private const val PAGE_SIZE = 20
        private const val WBI_KEY = "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png"
        private val COOKIES = mapOf("SESSDATA" to "session", "DedeUserID" to "42")

        /** 第几遍读到第几页，编号接口排在那一遍所有的页后面 */
        fun positionOfPage(read: Int, page: Int): Int = read * 100 + page
    }
}

/** 几个网易云歌单，歌单详情一次给出全部编号，歌曲详情要另外问 */
internal class SimulatedNetease(private val plan: FaultPlan) {
    private enum class ListFault {
        TOTAL_BIGGER, TOTAL_SMALLER, TOTAL_ZERO, NOTHING_LISTED, SONG_MISSING, SONG_ONLY_IN_DETAILS, SONG_TWICE, ONLY_DETAILS,
        SHORT_BUT_CONSISTENT, OTHER_PLAYLIST, ENTRY_WITHOUT_ID, ENTRY_NULL, REFUSED
    }

    private enum class SongFault { SOME_MISSING, REFUSED }

    val playlists = LinkedHashMap<Long, SimulatedContent<Long>>()
    private val reads = HashMap<Long, Int>()
    private val shortened = HashSet<Long>()
    private var songLookups = 0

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

    fun startRound() {
        reads.clear()
        shortened.clear()
        songLookups = 0
    }

    private fun playlist(id: Long): String {
        val read = (reads[id] ?: 0) + 1
        reads[id] = read
        val random = plan.random("netease $id $read")
        // 和 B 站一样，看不出错的回答一轮里只有一次
        val fault = plan.pick(ListFault.entries, random).takeUnless { it == ListFault.SHORT_BUT_CONSISTENT && !shortened.add(id) }
        if (fault == ListFault.REFUSED) return refuse(random)
        val songs = playlists.getValue(id).at(read).filter { fault != ListFault.SHORT_BUT_CONSISTENT || random.nextBoolean() }
        val detailed = songs.filterNot(::isDelisted).take(SHOWN_WITH_DETAILS)
        val listed = songs.mapTo(ArrayList<Any>()) { JSONObject().put("id", it) }
        val lost = when (fault) {
            ListFault.SONG_MISSING -> songs.randomOrNull(random)
            ListFault.SONG_ONLY_IN_DETAILS -> detailed.randomOrNull(random)
            else -> null
        }
        if (lost != null) listed.removeAt(songs.indexOf(lost))
        when (fault) {
            ListFault.NOTHING_LISTED -> listed.clear()
            ListFault.SONG_TWICE -> if (listed.size > 1) listed[0] = listed[1]
            ListFault.ENTRY_WITHOUT_ID -> listed.damageOne(random, JSONObject())
            ListFault.ENTRY_NULL -> listed.damageOne(random, JSONObject.NULL)
            else -> Unit
        }
        val total = when (fault) {
            ListFault.TOTAL_BIGGER -> songs.size + random.nextInt(1, 21)
            ListFault.TOTAL_SMALLER -> random.nextInt(maxOf(songs.size, 1))
            ListFault.TOTAL_ZERO -> 0
            ListFault.SONG_ONLY_IN_DETAILS -> listed.size
            else -> songs.size
        }
        val playlist = JSONObject().put("id", if (fault == ListFault.OTHER_PLAYLIST) id + 1 else id).put("name", "Mix").put("trackCount", total)
            .put("tracks", if (fault == ListFault.NOTHING_LISTED) JSONArray() else JSONArray(detailed.map(::details)))
        if (fault != ListFault.ONLY_DETAILS) playlist.put("trackIds", JSONArray(listed))
        return JSONObject().put("code", 200).put("playlist", playlist).toString()
    }

    private fun songs(ids: List<Long>): String {
        songLookups += 1
        val random = plan.random("netease songs $songLookups")
        val fault = plan.pick(SongFault.entries, random)
        if (fault == SongFault.REFUSED) return refuse(random)
        val known = ids.filterNot(::isDelisted).filter { fault != SongFault.SOME_MISSING || random.nextBoolean() }
        return JSONObject().put("code", 200).put("songs", JSONArray(known.map(::details))).toString()
    }

    private fun details(id: Long) = JSONObject().put("id", id).put("name", "Song $id").put("dt", 1_000).put("ar", JSONArray())

    private fun refuse(random: Random): String = when (random.nextInt(4)) {
        0 -> throw IOException("HTTP 429: slow down")
        1 -> """{"code":405,"message":"slow down"}"""
        2 -> """{"code":200}"""
        else -> throw SocketTimeoutException("timeout")
    }

    private companion object {
        const val SHOWN_WITH_DETAILS = 10
        val COOKIES = mapOf("MUSIC_U" to "token")
    }
}

/** 下架的歌一直留在歌单里，只是拿不到详情 */
internal fun isDelisted(id: Long): Boolean = id % 7L == 0L

private fun MutableList<Any>.damageOne(random: Random, damaged: Any) {
    if (isNotEmpty()) this[random.nextInt(size)] = damaged
}

/** 不留调用记录，跑几千轮也不会越来越慢 */
private inline fun <reified T : Any> stub(answer: Answer<Any?>): T =
    mock(T::class.java, withSettings().stubOnly().defaultAnswer(answer))
