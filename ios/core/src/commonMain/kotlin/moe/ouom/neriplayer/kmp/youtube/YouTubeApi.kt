package moe.ouom.neriplayer.kmp.youtube

import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.SearchPage
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpResponse
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.get
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.items
import moe.ouom.neriplayer.kmp.net.list
import moe.ouom.neriplayer.kmp.net.long
import moe.ouom.neriplayer.kmp.net.parseJsonObject
import moe.ouom.neriplayer.kmp.net.path
import moe.ouom.neriplayer.kmp.net.requireSuccess
import moe.ouom.neriplayer.kmp.net.string
import moe.ouom.neriplayer.kmp.bilibili.parseClock

/** 登录后随请求带上的东西 */
internal class YouTubePass(
    val headers: Map<String, String>,
    val visitorData: String,
    /** 换过账号之后，旧请求带回来的 Cookie 不能混进新账号 */
    val account: Int,
    /** 认得出是哪一次登录，应用重开以后也一样。只拿来比较 */
    val identity: String = ""
)

internal interface YouTubeSession {
    /** 没登录时返回 null；[renew] 表示刚被当成游客，先续期再给 */
    suspend fun pass(renew: Boolean): YouTubePass?

    /** 平台会在响应里换新 Cookie，不收下登录很快就失效 */
    suspend fun received(pass: YouTubePass, cookies: Map<String, String>)
}

/** 用户对 YouTube 内容的偏好 */
internal interface YouTubePreferences {
    /** 关掉后一个请求都不发 */
    val isEnabled: Boolean
    val language: String
    val country: String
    /** 先用哪个客户端取音频，认不出的当作自动 */
    val player: String

    fun filter(json: String): String
}

/**
 * YouTube Music 的搜索与播放。
 *
 * 播放走 visionOS 与 Android VR 这两个直接返回音频地址的客户端，和安卓端匿名播放的首选顺序一致
 */
internal class YouTubeApi(private val http: HttpTransport) {
    private class PlayerClient(
        val id: String,
        val name: String,
        val version: String,
        val userAgent: String,
        val device: Map<String, String>
    )

    private val lock = Mutex()
    private var visitorData: String? = null

    /** 只有浏览和搜索带登录，播放走的客户端不认网页的登录 */
    var session: YouTubeSession? = null
    var preferences: YouTubePreferences? = null

    suspend fun search(keyword: String, cursor: String?): SearchPage {
        var songs = searchMusic(keyword, SONG_FILTER, cursor)
        // 前几页可能整页都认不出或者被过滤了，后面还有
        var empty = 0
        while (cursor == null && songs.songs.isEmpty() && songs.cursor != null && empty++ < MAX_EMPTY_PAGES) songs = searchMusic(keyword, SONG_FILTER, songs.cursor)
        if (songs.songs.isNotEmpty() || cursor != null) return songs
        // 部分地区不登录就没有歌曲分类，但综合结果里仍有单曲，再补上视频
        val mixed = searchMixed(keyword)
        val videos = searchMusic(keyword, VIDEO_FILTER, null)
        return videos.copy(songs = (mixed + videos.songs).distinctBy { it.key })
    }

    private suspend fun searchMixed(keyword: String): List<Song> =
        request(keyword, filter = null, cursor = null).sections()
            .flatMap { section -> listOf("itemSectionRenderer", "musicShelfRenderer", "musicCardShelfRenderer").flatMap { section[it].list("contents") } }
            .map { it["musicResponsiveListItemRenderer"] }
            // 点标题就能播的才是歌，播客和主播页点进去是详情
            .filter { row ->
                val title = row.titleRun()
                title.path("navigationEndpoint", "watchEndpoint") != null || title["navigationEndpoint"] == null && row["playlistItemData"].string("videoId") != null
            }
            .mapNotNull { it.toSong() }

    private suspend fun request(keyword: String, filter: String?, cursor: String?): JsonObject = parse(
        music("search") {
            if (cursor == null) {
                put("query", keyword)
                filter?.let { put("params", it) }
            } else {
                put("continuation", cursor)
            }
        }
    )

    private fun JsonObject.sections(): List<JsonElement> =
        path("contents", "tabbedSearchResultsRenderer").list("tabs").firstOrNull()
            .path("tabRenderer", "content", "sectionListRenderer").list("contents")

    private fun JsonElement?.titleRun(): JsonElement? = list("flexColumns").firstOrNull().runs().firstOrNull()

    /** 标题有时不分段，整个写在 simpleText 里 */
    private fun JsonElement?.runs(): List<JsonElement> = path("musicResponsiveListItemFlexColumnRenderer", "text").let { text ->
        text.list("runs").ifEmpty { listOfNotNull(text.string("simpleText")?.let { JsonObject(mapOf("text" to JsonPrimitive(it))) }) }
    }

    /** 下一页有时不是新的一节，而是接在原来那一节后面的几行 */
    private fun JsonObject.appendedRows(): List<JsonElement> = listOf("onResponseReceivedActions", "onResponseReceivedCommands")
        .flatMap { list(it) }.flatMap { it["appendContinuationItemsAction"].list("continuationItems") }

    private suspend fun searchMusic(keyword: String, filter: String, cursor: String?): SearchPage {
        val root = request(keyword, filter, cursor)
        val sections = root.sections()
        val shelf = root.path("continuationContents", "musicShelfContinuation")
            ?: sections.firstNotNullOfOrNull { it["musicShelfRenderer"] }
        val rows = shelf.list("contents").ifEmpty { root.appendedRows() }
        val next = shelf.list("continuations").firstOrNull().path("nextContinuationData").string("continuation")
            ?: rows.lastOrNull().path("continuationItemRenderer", "continuationEndpoint", "continuationCommand").string("token")
        // 回来的还是这一页的标记时，再要也是同一页
        val following = next.takeIf { it != cursor }
        return SearchPage(
            songs = rows.mapNotNull { it["musicResponsiveListItemRenderer"].toSong() },
            hasMore = following != null,
            cursor = following
        )
    }

    private fun JsonElement?.toSong(): Song? {
        val columns = list("flexColumns").map { it.runs() }
        val titleRun = columns.firstOrNull()?.firstOrNull()
        val videoId = this["playlistItemData"].string("videoId")
            ?: titleRun.path("navigationEndpoint", "watchEndpoint").string("videoId")
            ?: return null
        // 不分段的写法里，歌手、播放量和时长都挤在一起
        val details = columns.getOrNull(1).orEmpty().let { runs ->
            val whole = runs.singleOrNull()?.takeIf { it["navigationEndpoint"] == null }.string("text")?.takeIf { " • " in it } ?: return@let runs
            whole.split(" • ").map { JsonObject(mapOf("text" to JsonPrimitive(it))) }
        }
        val pages = details.mapNotNull { run ->
            val endpoint = run.path("navigationEndpoint", "browseEndpoint")
            val type = endpoint.path("browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig")
                .string("pageType")
            run.string("text")?.let { text -> type to text }
        }
        val artist = pages.filter { it.first == "MUSIC_PAGE_TYPE_ARTIST" || it.first == "MUSIC_PAGE_TYPE_USER_CHANNEL" }
            .joinToString(" / ") { it.second }
            .ifEmpty { details.mapNotNull { it.string("text")?.trim() }.filter { it != "•" && !CLOCK.matches(it) && !VIEWS.containsMatchIn(it) }.let { it.getOrNull(1) ?: it.firstOrNull() }.orEmpty() }
        val duration = details.mapNotNull { it.string("text") }.lastOrNull { CLOCK.matches(it) }
        return Song(
            platform = Platform.YOUTUBE,
            id = videoId,
            title = titleRun.string("text") ?: return null,
            artist = artist,
            album = pages.firstOrNull { it.first == "MUSIC_PAGE_TYPE_ALBUM" }?.second.orEmpty(),
            durationMs = parseClock(duration) * 1000L,
            coverUrl = largeThumbnail(
                path("thumbnail", "musicThumbnailRenderer", "thumbnail").list("thumbnails").lastOrNull().string("url")
            )
        )
    }

    suspend fun resolve(song: Song, quality: AudioQuality): ResolvedStream {
        var failure: NeriException? = null
        val preferred = preferences?.player.orEmpty()
        for (client in PLAYER_CLIENTS.sortedByDescending { it.name.equals(preferred, ignoreCase = true) }) {
            try {
                return resolveWith(client, song, quality)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: NeriException) {
                // 断网时换客户端没有意义
                if (error.kind == ErrorKind.OFFLINE || error.kind == ErrorKind.TIMEOUT) throw error
                failure = failure ?: error
            }
        }
        throw failure ?: NeriException(ErrorKind.UNAVAILABLE, "youtube gave no audio")
    }

    private suspend fun resolveWith(client: PlayerClient, song: Song, quality: AudioQuality): ResolvedStream {
        val visitor = currentVisitorData()
        val root = post(
            url = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false&id=${song.id}",
            headers = mapOf(
                "User-Agent" to client.userAgent,
                "Origin" to "https://www.youtube.com",
                "X-YouTube-Client-Name" to client.id,
                "X-YouTube-Client-Version" to client.version,
                "X-Goog-Visitor-Id" to visitor
            ),
            body = buildJsonObject {
                putJsonObject("context") {
                    putJsonObject("client") {
                        put("clientName", client.name)
                        put("clientVersion", client.version)
                        put("hl", "zh-CN")
                        put("gl", "US")
                        put("visitorData", visitor)
                        client.device.forEach { (key, value) -> put(key, value) }
                    }
                }
                put("videoId", song.id)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }
        )
        val status = root["playabilityStatus"].string("status")
        if (status != "OK") {
            val kind = if (status == "LOGIN_REQUIRED") ErrorKind.LOGIN_REQUIRED else ErrorKind.UNAVAILABLE
            throw NeriException(kind, "youtube ${client.name}: $status")
        }
        // 系统播放器只认 AAC，Opus 轨不能用
        val formats = root["streamingData"].list("adaptiveFormats")
            .filter { it.string("mimeType")?.startsWith("audio/mp4") == true && it.string("url") != null }
            .sortedBy { it.long("bitrate") ?: 0L }
        fun atLeast(bitrate: Long) = formats.firstOrNull { (it.long("bitrate") ?: 0L) >= bitrate } ?: formats.lastOrNull()
        val picked = when (quality.fit(Platform.YOUTUBE)) {
            AudioQuality.LOW -> formats.firstOrNull()
            AudioQuality.STANDARD -> atLeast(96_000)
            AudioQuality.HIGH -> atLeast(128_000)
            else -> formats.lastOrNull()
        }
            ?: throw NeriException(ErrorKind.UNAVAILABLE, "youtube ${client.name}: no AAC audio")
        val bitrate = ((picked.long("averageBitrate") ?: picked.long("bitrate") ?: 0L) / 1000L).toInt()
        return ResolvedStream(
            url = requireNotNull(picked.string("url")),
            headers = mapOf("User-Agent" to client.userAgent),
            mimeType = "audio/mp4",
            fileExtension = "m4a",
            contentLength = picked.long("contentLength") ?: 0L,
            bitrateKbps = bitrate,
            cacheKey = "youtube-${song.id}-${picked.int("itag") ?: 0}",
            quality = when {
                bitrate >= 160 -> AudioQuality.LOSSLESS
                bitrate >= 128 -> AudioQuality.HIGH
                bitrate >= 96 -> AudioQuality.STANDARD
                else -> AudioQuality.LOW
            },
            resolvedAtMs = Clock.System.now().toEpochMilliseconds()
        )
    }

    /** 匿名访客标识，没有它播放接口会要求登录 */
    private suspend fun currentVisitorData(): String {
        lock.withLock { visitorData }?.let { return it }
        val root = post(
            url = "https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false",
            headers = mapOf("User-Agent" to WEB_USER_AGENT),
            body = buildJsonObject { putJsonObject("context") { putJsonObject("client") { webClient() } } }
        )
        val fresh = root["responseContext"].string("visitorData")
            ?: throw NeriException(ErrorKind.BAD_RESPONSE, "youtube gave no visitor id")
        lock.withLock { visitorData = fresh }
        return fresh
    }

    private fun JsonObjectBuilder.webClient(visitor: String? = null) {
        put("clientName", "WEB_REMIX")
        put("clientVersion", WEB_VERSION)
        put("hl", preferences?.language ?: "zh-CN")
        put("gl", preferences?.country ?: "US")
        visitor?.let { put("visitorData", it) }
    }

    private fun webHeaders(): Map<String, String> = mapOf(
        "User-Agent" to WEB_USER_AGENT,
        "Origin" to "https://music.youtube.com",
        "Referer" to "https://music.youtube.com/",
        "X-YouTube-Client-Name" to "67",
        "X-YouTube-Client-Version" to WEB_VERSION
    )

    /**
     * YouTube Music 的浏览和搜索接口，返回响应原文。
     *
     * 登录失效时公开内容退回游客身份继续看；[personal] 的内容离不开账号，续期一次还不行就抛出
     */
    suspend fun music(path: String, personal: Boolean = false, fields: JsonObjectBuilder.() -> Unit): String {
        requireEnabled()
        for (renew in listOf(false, true)) {
            val pass = session?.pass(renew) ?: break
            val response = music(path, pass, fields)
            if (response.status == 401 || response.status == 403) continue
            val text = response.requireSuccess("youtube").text()
            if (!personal || !saysSignedOut(text)) return filtered(text)
        }
        if (personal) throw NeriException(ErrorKind.LOGIN_REQUIRED, "youtube login needed")
        return filtered(music(path, null, fields).requireSuccess("youtube").text())
    }

    private fun requireEnabled() {
        if (preferences?.isEnabled == false) throw NeriException(ErrorKind.UNAVAILABLE, "youtube is turned off in settings")
    }

    private suspend fun filtered(text: String): String = preferences?.let { withContext(Dispatchers.Default) { it.filter(text) } } ?: text

    suspend fun music(path: String, pass: YouTubePass?, fields: JsonObjectBuilder.() -> Unit): HttpResponse {
        val response = send(
            url = "https://music.youtube.com/youtubei/v1/$path?prettyPrint=false",
            headers = webHeaders() + pass?.headers.orEmpty(),
            body = buildJsonObject {
                putJsonObject("context") { putJsonObject("client") { webClient(pass?.visitorData) } }
                fields()
            }
        )
        if (pass != null) session?.received(pass, response.cookies)
        return response
    }

    private suspend fun post(url: String, headers: Map<String, String>, body: JsonObject): JsonObject =
        parse(send(url, headers, body).requireSuccess("youtube").text())

    private suspend fun parse(text: String): JsonObject = withContext(Dispatchers.Default) { parseJsonObject(text) }

    private suspend fun send(url: String, headers: Map<String, String>, body: JsonObject): HttpResponse {
        requireEnabled()
        return withContext(Dispatchers.Default) {
            http.execute(
                HttpRequest(
                    url = url,
                    method = "POST",
                    headers = headers + ("Content-Type" to "application/json"),
                    body = body.toString().encodeToByteArray()
                )
            )
        }
    }

    companion object {
        /** 列表只给 120 像素的小图，改尺寸参数就能拿到同一张大图 */
        fun largeThumbnail(url: String?): String? = url?.ifBlank { null }?.replace(THUMBNAIL_SIZE, "=w544-h544-l90-rj")

        private const val WEB_VERSION = "1.20260403.09.00"
        private const val WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36"
        fun saysSignedOut(text: String): Boolean = SIGNED_OUT.containsMatchIn(text)

        /** 响应里平台自己记的“这次请求没登录” */
        private val SIGNED_OUT = Regex(""""key"\s*:\s*"logged_in"\s*,\s*"value"\s*:\s*"0"""")
        private const val SONG_FILTER = "EgWKAQIIAWoKEAkQBRAKEAMQBA=="
        private const val VIDEO_FILTER = "EgWKAQIQAWoKEAkQChAFEAMQBA=="
        private val CLOCK = Regex("""\d{1,2}(:\d{2}){1,2}""")
        private val VIEWS = Regex("""^\d[\d.,]*\s?[KMB万萬亿億]?\s?(views|plays|次观看|次觀看|次播放|回視聴|回再生)""", RegexOption.IGNORE_CASE)
        private const val MAX_EMPTY_PAGES = 3
        private val THUMBNAIL_SIZE = Regex("""=w\d+-h\d+.*$""")
        private val PLAYER_CLIENTS = listOf(
            PlayerClient(
                id = "101",
                name = "VISIONOS",
                version = "0.1",
                userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 " +
                    "(KHTML, like Gecko) Version/18.0 Safari/605.1.15",
                device = mapOf(
                    "platform" to "MOBILE", "deviceMake" to "Apple", "deviceModel" to "RealityDevice14,1",
                    "osName" to "visionOS", "osVersion" to "1.3.21O771"
                )
            ),
            PlayerClient(
                id = "28",
                name = "ANDROID_VR",
                version = "1.65.10",
                userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 " +
                    "(Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                device = mapOf(
                    "platform" to "MOBILE", "deviceMake" to "Oculus", "deviceModel" to "Quest 3",
                    "osName" to "Android", "osVersion" to "12L", "androidSdkVersion" to "32"
                )
            )
        )
    }
}
