package moe.ouom.neriplayer.kmp.bilibili

import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import moe.ouom.neriplayer.data.model.bilibili.playback.BiliAudioStreamInfo
import moe.ouom.neriplayer.data.model.bilibili.playback.BiliQuality
import moe.ouom.neriplayer.kmp.crypto.Md5
import moe.ouom.neriplayer.kmp.crypto.hmacSha256Hex
import moe.ouom.neriplayer.kmp.model.ArtistRef
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.CollectionDetail
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.SearchPage
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.appendQuery
import moe.ouom.neriplayer.kmp.net.asText
import moe.ouom.neriplayer.kmp.net.bool
import moe.ouom.neriplayer.kmp.net.cookieHeader
import moe.ouom.neriplayer.kmp.net.encodeQuery
import moe.ouom.neriplayer.kmp.net.get
import moe.ouom.neriplayer.kmp.net.httpsUrl
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.items
import moe.ouom.neriplayer.kmp.net.list
import moe.ouom.neriplayer.kmp.net.long
import moe.ouom.neriplayer.kmp.net.parseJsonObject
import moe.ouom.neriplayer.kmp.net.path
import moe.ouom.neriplayer.kmp.net.requireSuccess
import moe.ouom.neriplayer.kmp.net.string
import moe.ouom.neriplayer.platform.bilibili.playback.quality.selectStreamByPreference

internal data class BiliProfile(val mid: Long, val name: String, val avatarUrl: String?)

internal class BiliApi(private val http: HttpTransport) {
    private val lock = Mutex()
    private var loginCookies: Map<String, String> = emptyMap()

    /** [loginCookies] 是哪个账号的 */
    private var loginUser: String? = null
    private var anonymousCookies: Map<String, String> = emptyMap()
    private var anonymousAt = 0L
    private var mixinKey: String? = null
    private var mixinAt = 0L

    /** 看过详情的单 P 视频，要放的时候不用再问一遍它的那一 P */
    private val onlyParts = LinkedHashMap<String, Long>()

    suspend fun setCookies(cookies: Map<String, String>, userId: String? = null) = lock.withLock {
        loginCookies = cookies
        loginUser = userId
    }

    // region 搜索与列表

    /** [duration] 是平台的时长分档：0 不限，1 十分钟内，2 半小时内，3 一小时内，4 更长 */
    suspend fun search(keyword: String, page: Int, duration: Int = 0): SearchPage =
        searchVideos(keyword, page, duration).let { (videos, hasMore) -> SearchPage(songs = videos.map { it.first }, hasMore = hasMore) }

    /** 连同播放量一起返回，挑音源时要参考 */
    suspend fun searchVideos(keyword: String, page: Int, duration: Int = 0): Pair<List<Pair<Song, Long?>>, Boolean> {
        val data = signed(
            "https://api.bilibili.com/x/web-interface/wbi/search/type",
            mapOf(
                "search_type" to "video", "keyword" to keyword, "order" to "totalrank",
                "duration" to duration.toString(), "tids" to MUSIC_ZONE, "page" to (page + 1).toString()
            )
        )
        val videos = data.list("result").filter { it.string("type") == "video" }.mapNotNull { item ->
            val bvid = item.string("bvid") ?: return@mapNotNull null
            Song(
                platform = Platform.BILIBILI,
                id = bvid,
                title = plainText(item.string("title")).ifEmpty { return@mapNotNull null },
                artist = plainText(item.string("author")),
                artists = listOf(ArtistRef((item.long("mid") ?: 0L).toString(), plainText(item.string("author")))),
                durationMs = parseClock(item.string("duration")) * 1000L,
                coverUrl = httpsUrl(item.string("pic"))
            ) to item.long("play")
        }
        return videos to (page + 1 < (data.int("numPages") ?: 1))
    }

    suspend fun hotVideos(limit: Int = 30): List<Song> {
        val url = appendQuery(
            "https://app.bilibili.com/x/v2/rank/region",
            mapOf("rid" to MUSIC_ZONE, "type" to "all", "pn" to "1", "ps" to limit.toString())
        )
        return get(url).requireBiliOk("hot videos").list("data").mapNotNull { item ->
            val aid = item.long("param")?.takeIf { it > 0 } ?: return@mapNotNull null
            Song(
                platform = Platform.BILIBILI,
                id = BiliVideoId.fromAid(aid),
                title = plainText(item.string("title")).ifEmpty { return@mapNotNull null },
                artist = plainText(item.string("name")),
                artists = listOf(ArtistRef((item.long("mid") ?: 0L).toString(), plainText(item.string("name")))),
                durationMs = (item.long("duration") ?: 0L) * 1000L,
                coverUrl = httpsUrl(item.string("cover"))
            )
        }
    }

    /** 一个视频的全部分 P，每一 P 是一首歌 */
    suspend fun video(ref: CollectionRef): CollectionDetail {
        val data = signed("https://api.bilibili.com/x/web-interface/wbi/view", mapOf("bvid" to ref.id))
        val owner = data["owner"]
        val title = data.string("title") ?: ref.title
        val cover = httpsUrl(data.string("pic")) ?: ref.coverUrl
        val pages = data.list("pages")
        pages.singleOrNull().long("cid")?.let { rememberOnlyPart(ref.id, it) }
        val songs = pages.mapNotNull { page ->
            val cid = page.long("cid") ?: return@mapNotNull null
            Song(
                platform = Platform.BILIBILI,
                id = ref.id,
                // 只有一 P 的和搜索结果、收藏夹里的是同一首，安卓也这样认
                partId = if (pages.size > 1) cid else 0,
                title = if (pages.size > 1) page.string("part") ?: title else title,
                artist = owner.string("name").orEmpty(),
                album = if (pages.size > 1) title else "",
                artists = listOf(ArtistRef((owner.long("mid") ?: 0L).toString(), owner.string("name").orEmpty())),
                durationMs = (page.long("duration") ?: 0L) * 1000L,
                coverUrl = cover
            )
        }
        return CollectionDetail(
            ref = ref.copy(
                title = title, coverUrl = cover, subtitle = owner.string("name").orEmpty(), trackCount = songs.size
            ),
            description = data.string("desc").orEmpty(),
            songs = songs
        )
    }

    suspend fun favoriteFolders(mid: Long): List<CollectionRef> =
        get(appendQuery("https://api.bilibili.com/x/v3/fav/folder/created/list-all", mapOf("up_mid" to mid.toString())))
            .requireBiliOk("favorite folders")["data"].list("list").mapNotNull { folder ->
                CollectionRef(
                    platform = Platform.BILIBILI,
                    kind = CollectionKind.FAVORITE_FOLDER,
                    id = (folder.long("id") ?: return@mapNotNull null).toString(),
                    title = folder.string("title") ?: return@mapNotNull null,
                    trackCount = folder.int("media_count") ?: 0,
                    coverUrl = httpsUrl(folder.string("cover"))
                )
            }

    /**
     * 收藏夹里每一样东西的类型和数字编号，平台最多给一千个，正好给满时后面可能还有
     *
     * 空收藏夹会明确给出空数组。没给，或者有一个读不懂时抛出：少报一个，就看不出已经给满了
     */
    suspend fun favoriteIds(folder: Long): List<Pair<Int, Long>> {
        val named = get(appendQuery("https://api.bilibili.com/x/v3/fav/resource/ids", mapOf("media_id" to folder.toString(), "platform" to "web")))
            .requireBiliOk("favorite ids")["data"] as? JsonArray ?: throw unreadable(folder.toString())
        return named.map { item ->
            val type = item.int("type")?.takeIf { it > 0 } ?: throw unreadable(folder.toString())
            type to (item.resourceId() ?: throw unreadable(folder.toString()))
        }
    }

    private fun JsonElement.resourceId(): Long? = long("id")?.takeIf { it > 0 }

    private fun unreadable(folder: String) = NeriException(ErrorKind.BAD_RESPONSE, "bilibili did not say what is in the folder $folder")

    /** 只有自己看得到的新收藏夹，返回编号 */
    suspend fun createFavorites(title: String): Long =
        act("https://api.bilibili.com/x/v3/fav/folder/add", mapOf("title" to title, "privacy" to "1"))["data"].long("id")
            ?: throw NeriException(ErrorKind.BAD_RESPONSE, "bilibili did not say which folder was created")

    /** 已经在收藏夹里时返回 false */
    suspend fun addFavorite(folder: Long, aid: Long): Boolean {
        val answer = send("https://api.bilibili.com/x/v3/fav/resource/deal", mapOf("rid" to aid.toString(), "type" to "2", "add_media_ids" to folder.toString()))
        if (answer.int("code") == ALREADY_SAVED) return false
        answer.requireBiliOk("action")
        return true
    }

    suspend fun removeFavorites(folder: Long, aids: List<Long>) {
        act(
            "https://api.bilibili.com/x/v3/fav/resource/batch-del",
            mapOf("resources" to aids.joinToString(",") { "$it:2" }, "media_id" to folder.toString(), "platform" to "web")
        )
    }

    /** [isWhole] 时必须读完整，读不完就抛出 */
    suspend fun favoriteFolder(ref: CollectionRef, isWhole: Boolean = false): CollectionDetail {
        val songs = ArrayList<Song>()
        var cover = ref.coverUrl
        readFavorites(ref.id, isWhole) { data ->
            cover = cover ?: httpsUrl(data["info"].string("cover"))
            data.list("medias").mapNotNullTo(songs) { it.toFavoriteSong() }
        }
        return CollectionDetail(ref.copy(coverUrl = cover, trackCount = songs.size), songs = songs)
    }

    /** 收藏夹里所有视频的数字编号，失效的也算。一页页翻，读不完就抛出 */
    suspend fun favoriteVideoIds(folder: Long): List<Long> = buildList {
        readFavorites(folder.toString(), isWhole = true) { data ->
            data.list("medias").filter { it.int("type") == 2 }.mapNotNullTo(this) { it.resourceId() }
        }
    }

    private suspend fun readFavorites(folder: String, isWhole: Boolean, read: (JsonElement?) -> Unit) {
        var page = 1
        while (page <= MAX_FAVORITE_PAGES) {
            val data = get(
                appendQuery(
                    "https://api.bilibili.com/x/v3/fav/resource/list",
                    mapOf("media_id" to folder, "pn" to page.toString(), "ps" to "20", "order" to "mtime", "platform" to "web")
                )
            ).requireBiliOk("favorite folder")["data"]
            if (isWhole && !data.describes(folder)) throw unreadable(folder)
            read(data)
            if (!data.bool("has_more")) break
            page++
            if (isWhole && page > MAX_FAVORITE_PAGES) throw NeriException(ErrorKind.BAD_RESPONSE, "the folder $folder is too long to be read completely")
            // 连续翻页太快会触发 412 风控
            delay(PAGE_GAP_MS)
        }
    }

    /** 成功却没说是哪个收藏夹，没带内容这个字段，或者给了条目却一个都读不懂，都不等于空的 */
    private fun JsonElement?.describes(folder: String): Boolean {
        val items = list("medias")
        if (this !is JsonObject || "medias" !in this || this["info"].string("id") != folder) return false
        return items.isEmpty() || items.any { it.resourceId() != null }
    }

    private fun JsonElement.toFavoriteSong(): Song? {
        // type 2 是视频；失效的稿件只剩占位标题，留着也播不了
        if (int("type") != 2 || int("attr") == 9 || int("attr") == 1) return null
        val upper = this["upper"]
        return Song(
            platform = Platform.BILIBILI,
            id = string("bvid") ?: string("bv_id") ?: return null,
            title = string("title") ?: return null,
            artist = upper.string("name").orEmpty(),
            artists = listOf(ArtistRef((upper.long("mid") ?: 0L).toString(), upper.string("name").orEmpty())),
            durationMs = (long("duration") ?: 0L) * 1000L,
            coverUrl = httpsUrl(string("cover"))
        )
    }

    suspend fun profile(): BiliProfile? {
        val answer = get(NAV_URL)
        if (answer.int("code") == SIGNED_OUT) return null
        // 被风控拦下来不等于没登录
        if (answer.asksForVerification()) throw NeriException(ErrorKind.RATE_LIMITED, "bilibili wants a verification")
        val data = answer.requireBiliOk("profile")["data"]
        if (data.string("isLogin") == null) throw NeriException(ErrorKind.BAD_RESPONSE, "bilibili did not say who is signed in")
        if (!data.bool("isLogin")) return null
        return BiliProfile(
            mid = data.long("mid") ?: return null,
            name = data.string("uname").orEmpty(),
            avatarUrl = httpsUrl(data.string("face"))
        )
    }

    // endregion

    // region 取流

    suspend fun resolve(song: Song, quality: AudioQuality): ResolvedStream {
        val (bvid, page) = BiliVideoId.legacy(song.id) ?: (song.id to 1)
        val cid = song.partId.takeIf { it > 0 } ?: partId(bvid, page)
        val streams = audioStreams(bvid, cid)
        val picked = selectStreamByPreference(streams, quality.key(Platform.BILIBILI))
            ?: throw NeriException(ErrorKind.UNAVAILABLE, "bilibili gave no audio for ${song.id}")
        return ResolvedStream(
            url = picked.url,
            headers = STREAM_HEADERS,
            mimeType = "audio/mp4",
            fileExtension = "m4a",
            bitrateKbps = picked.bitrateKbps,
            cacheKey = "bili-${song.id}-$cid-${picked.id ?: 0}",
            quality = picked.toQuality(),
            resolvedAtMs = Clock.System.now().toEpochMilliseconds(),
            videoId = bvid,
            videoPart = cid
        )
    }

    suspend fun isSignedIn(): Boolean = lock.withLock { !loginCookies["SESSDATA"].isNullOrBlank() }

    /** CC 字幕清单的原文；没登录时平台不给，直接返回空 */
    suspend fun subtitles(song: Song): String? {
        if (!isSignedIn()) return null
        val (bvid, page) = BiliVideoId.legacy(song.id) ?: (song.id to 1)
        val aid = BiliVideoId.toAid(bvid) ?: return null
        val cid = song.partId.takeIf { it > 0 } ?: partId(bvid, page)
        return signed("https://api.bilibili.com/x/player/wbi/v2", mapOf("aid" to "$aid", "cid" to "$cid"))["subtitle"]?.toString()
    }

    /** 字幕文件只在哔哩哔哩自己的域名下，别的地址不能带着登录信息去取 */
    suspend fun subtitleText(url: String): String {
        val address = if (url.startsWith("//")) "https:$url" else url
        val host = address.substringAfter("://").substringBefore('/').substringBefore(':').lowercase()
        val isTrusted = address.startsWith("https://") && TRUSTED_HOSTS.any { host == it || host.endsWith(".$it") }
        if (!isTrusted) throw NeriException(ErrorKind.UNAVAILABLE, "unexpected subtitle host")
        return get(address).toString()
    }

    /** 这首歌对应视频里的哪一 P */
    suspend fun partOf(song: Song): Long {
        val (bvid, page) = BiliVideoId.legacy(song.id) ?: (song.id to 1)
        return song.partId.takeIf { it > 0 } ?: partId(bvid, page)
    }

    /** 看过详情、只有一 P 的视频，那一 P 的编号 */
    internal suspend fun onlyPart(bvid: String): Long? = lock.withLock { onlyParts[bvid] }

    private suspend fun rememberOnlyPart(bvid: String, cid: Long) = lock.withLock {
        if (onlyParts.size >= MAX_ONLY_PARTS) onlyParts.remove(onlyParts.keys.first())
        onlyParts[bvid] = cid
    }

    private suspend fun partId(bvid: String, page: Int): Long {
        if (page == 1) onlyPart(bvid)?.let { return it }
        return get(appendQuery("https://api.bilibili.com/x/player/pagelist", mapOf("bvid" to bvid)))
            .requireBiliOk("page list").list("data").getOrNull(page - 1).long("cid")
            ?: throw NeriException(ErrorKind.UNAVAILABLE, "bilibili video has no part $page: $bvid")
    }

    private suspend fun audioStreams(bvid: String, cid: Long): List<BiliAudioStreamInfo> {
        repeat(EMPTY_AUDIO_RETRIES) { attempt ->
            val data = signed(
                "https://api.bilibili.com/x/player/wbi/playurl",
                mapOf(
                    "bvid" to bvid, "cid" to cid.toString(), "fnval" to DASH_FLAGS, "fnver" to "0",
                    "fourk" to "0", "otype" to "json", "platform" to "pc"
                )
            )
            val streams = parseDashAudio(data["dash"])
            if (streams.isNotEmpty()) return streams
            delay(250L * (attempt + 1))
        }
        // 老视频没有 DASH 音轨，只能退回整段 MP4
        val data = signed(
            "https://api.bilibili.com/x/player/wbi/playurl",
            mapOf(
                "bvid" to bvid, "cid" to cid.toString(), "fnval" to "0", "fnver" to "0", "fourk" to "0",
                "otype" to "json", "platform" to "html5", "high_quality" to "1"
            )
        )
        val segment = data.list("durl").singleOrNull() ?: return emptyList()
        val url = httpsUrl(segment.string("url")) ?: return emptyList()
        return listOf(BiliAudioStreamInfo(null, "video/mp4", 0, null, url))
    }

    private fun parseDashAudio(dash: JsonElement?): List<BiliAudioStreamInfo> = buildList {
        dash.list("audio").mapNotNullTo(this) { it.toStream(null) }
        dash["flac"]["audio"].toStream("hires")?.let(::add)
        // 杜比全景声不加入候选：系统播放器解不了 B 站这种封装的 E-AC-3 流
    }

    private fun JsonElement?.toStream(tag: String?): BiliAudioStreamInfo? {
        val candidates = listOfNotNull(string("baseUrl") ?: string("base_url")) +
            (this["backupUrl"] ?: this["backup_url"]).items().mapNotNull { it.asText() }
        // P2P 节点（mcdn、szbdyd）经常断流，优先用正式 CDN
        val ordered = candidates.mapNotNull(::httpsUrl).sortedBy { url -> P2P_HOSTS.any { it in url } }
        val url = ordered.firstOrNull() ?: return null
        return BiliAudioStreamInfo(
            id = int("id"),
            mimeType = string("mimeType") ?: "audio/mp4",
            bitrateKbps = ((long("bandwidth") ?: 0L) / 1000L).toInt(),
            qualityTag = tag,
            url = url,
            candidateUrls = ordered
        )
    }

    // endregion

    // region 请求与签名

    internal suspend fun signed(url: String, params: Map<String, String>): JsonElement? {
        val label = url.substringAfterLast('/')
        // 没登录时偶尔会被拦下来要求验证，隔一会儿再问通常就好了
        repeat(VERIFICATION_RETRIES) { attempt ->
            signedOnce(url, params).takeUnless { it.asksForVerification() }?.let { return it.requireBiliOk(label)["data"] }
            delay(VERIFICATION_DELAY_MS * (attempt + 1))
        }
        val last = signedOnce(url, params)
        if (!last.asksForVerification()) return last.requireBiliOk(label)["data"]
        val kind = if (lock.withLock { loginCookies.isEmpty() }) ErrorKind.LOGIN_REQUIRED else ErrorKind.RATE_LIMITED
        throw NeriException(kind, "bilibili $label asks for verification")
    }

    private suspend fun signedOnce(url: String, params: Map<String, String>): JsonObject =
        get("$url?${BiliSignature.sign(params, currentMixinKey(), Clock.System.now().epochSeconds)}")

    /** 有的接口报 -352，有的报成功却只给一个凭证 */
    private fun JsonObject.asksForVerification(): Boolean = int("code") == -352 || (this["data"] as? JsonObject)?.keys == setOf("v_voucher")

    internal suspend fun get(url: String): JsonObject = withContext(Dispatchers.Default) {
        val cookies = effectiveCookies()
        val response = http.execute(HttpRequest(url, headers = headers(cookies)))
        parseJsonObject(response.requireSuccess("bilibili").text())
    }

    /** 以登录的账号做一次操作，写明了 [userId] 就只能是那个账号。结果不明时不重试，免得同一条评论发两遍 */
    internal suspend fun act(url: String, form: Map<String, String>, userId: String? = null): JsonObject = send(url, form, userId).requireBiliOk("action")

    /** 平台拒绝时也把回答交出去，由调用的地方看是为什么 */
    private suspend fun send(url: String, form: Map<String, String>, userId: String? = null): JsonObject = withContext(Dispatchers.Default) {
        val (cookies, owner) = lock.withLock { loginCookies to loginUser }
        if (userId != null && userId != owner) throw NeriException(ErrorKind.LOGIN_REQUIRED, "not signed in to this bilibili account")
        val csrf = cookies["bili_jct"].takeUnless { cookies["SESSDATA"].isNullOrBlank() || it.isNullOrBlank() }
            ?: throw NeriException(ErrorKind.LOGIN_REQUIRED, "bilibili login needed")
        val response = http.execute(
            HttpRequest(
                url = url,
                method = "POST",
                headers = headers(cookies) + ("Content-Type" to "application/x-www-form-urlencoded"),
                body = encodeQuery(form + ("csrf" to csrf)).encodeToByteArray()
            )
        )
        parseJsonObject(response.requireSuccess("bilibili action").text())
    }

    /** 记到观看历史里，[seconds] 是播放位置，-1 表示看完了。账号暂停了历史记录时什么都不发 */
    suspend fun reportProgress(bvid: String, part: Long, seconds: Long) {
        val login = lock.withLock { loginCookies["SESSDATA"] }
        if (login.isNullOrBlank()) return
        if (get("https://api.bilibili.com/x/v2/history/shadow").requireBiliOk("history switch").bool("data")) return
        // 问的工夫换了账号，不能记到新的那个头上
        if (lock.withLock { loginCookies["SESSDATA"] } != login) return
        act(
            "https://api.bilibili.com/x/click-interface/web/heartbeat",
            mapOf("bvid" to bvid, "cid" to part.toString(), "type" to "3", "played_time" to seconds.toString())
        )
    }

    private fun headers(cookies: Map<String, String>): Map<String, String> = buildMap {
        put("User-Agent", USER_AGENT)
        put("Referer", REFERER)
        cookieHeader(cookies)?.let { put("Cookie", it) }
    }

    private suspend fun effectiveCookies(): Map<String, String> = lock.withLock {
        if (loginCookies.isNotEmpty()) return@withLock loginCookies
        val now = Clock.System.now().toEpochMilliseconds()
        if (anonymousCookies.isEmpty() || now - anonymousAt > ANONYMOUS_TTL_MS) {
            val response = http.execute(
                HttpRequest("https://api.bilibili.com/x/frontend/finger/spi", headers = mapOf("User-Agent" to USER_AGENT))
            )
            val data = parseJsonObject(response.requireSuccess("bilibili fingerprint").text())["data"]
            anonymousCookies = buildMap {
                data.string("b_3")?.let { put("buvid3", it) }
                data.string("b_4")?.let { put("buvid4", it) }
            }
            anonymousAt = now
        }
        anonymousCookies
    }

    private suspend fun currentMixinKey(): String {
        val now = Clock.System.now().toEpochMilliseconds()
        lock.withLock { mixinKey?.takeIf { now - mixinAt < MIXIN_TTL_MS } }?.let { return it }
        val fresh = try {
            // 未登录时 nav 返回 -101，但仍然带着签名用的两个地址
            val image = get(NAV_URL).path("data", "wbi_img")
            BiliSignature.mixinKey(image.string("img_url"), image.string("sub_url"))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: NeriException) {
            mixinKeyFromTicket()
        }
        lock.withLock {
            mixinKey = fresh
            mixinAt = now
        }
        return fresh
    }

    private suspend fun mixinKeyFromTicket(): String {
        val seconds = Clock.System.now().epochSeconds
        val url = appendQuery(
            "https://api.bilibili.com/bapis/bilibili.api.ticket.v1.Ticket/GenWebTicket",
            mapOf(
                "key_id" to "ec02",
                "hexsign" to hmacSha256Hex("XgwSnGZ1p", "ts$seconds"),
                "context[ts]" to seconds.toString()
            )
        )
        val response = http.execute(HttpRequest(url, "POST", mapOf("User-Agent" to USER_AGENT), ByteArray(0)))
        val nav = parseJsonObject(response.requireSuccess("bilibili ticket").text()).path("data", "nav")
        return BiliSignature.mixinKey(nav.string("img"), nav.string("sub"))
    }

    // endregion

    companion object {
        val TRUSTED_HOSTS = listOf("hdslb.com", "bilibili.com")
        const val REFERER = "https://www.bilibili.com"
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/124.0.0.0 Safari/537.36"

        /** 取声音文件时必须带上，否则 403 */
        internal val STREAM_HEADERS = mapOf("Referer" to REFERER, "User-Agent" to USER_AGENT)
        private const val NAV_URL = "https://api.bilibili.com/x/web-interface/nav"
        private const val MUSIC_ZONE = "3"
        private const val SIGNED_OUT = -101
        /** 要收藏的已经在收藏夹里 */
        private const val ALREADY_SAVED = 11201
        private const val MAX_ONLY_PARTS = 200
        /** DASH 16 与 Hi-Res 相关标志位 */
        private const val DASH_FLAGS = "4048"
        private const val VERIFICATION_RETRIES = 2
        private const val VERIFICATION_DELAY_MS = 700L
        private const val EMPTY_AUDIO_RETRIES = 3
        private const val MAX_FAVORITE_PAGES = 100
        internal const val PAGE_GAP_MS = 120L
        private const val MIXIN_TTL_MS = 10 * 60 * 1000L
        private const val ANONYMOUS_TTL_MS = 60 * 60 * 1000L
        private val P2P_HOSTS = listOf(".mcdn.bilivideo", ".szbdyd.com")
    }
}

internal object BiliSignature {
    private val mixinIndex = intArrayOf(
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
        27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13
    )

    fun mixinKey(imageUrl: String?, subUrl: String?): String {
        val raw = listOf(imageUrl, subUrl).joinToString("") {
            it.orEmpty().substringAfterLast('/').substringBefore('.')
        }
        if (raw.length < 64) throw NeriException(ErrorKind.BAD_RESPONSE, "bilibili signing keys are missing")
        return buildString(32) { mixinIndex.forEach { append(raw[it]) } }
    }

    fun sign(params: Map<String, String>, mixinKey: String, epochSeconds: Long): String {
        val filtered = params.mapValues { (_, value) -> value.filterNot { it in "!'()*" } } +
            ("wts" to epochSeconds.toString())
        val query = encodeQuery(filtered.entries.sortedBy { it.key }.associate { it.key to it.value })
        return "$query&w_rid=${Md5.hex(query + mixinKey)}"
    }
}

/** avid 与 bvid 互换的公开算法 */
internal object BiliVideoId {
    private const val ALPHABET = "FcwAPNKTMug3GV5Lj7EJnHpWsx4tb8haYeviqBz6rkCy12mUSDQX9RdoZf"
    private const val XOR = 23442827791579L
    private const val MAX_AID = 1L shl 51
    private const val LEGACY_PAGES = 10_000L
    private const val FIRST_LEGACY = 1L shl 31
    private const val FIRST_LONG_AID = 100_000_000_000_000L

    fun fromAid(aid: Long): String {
        val out = "BV1000000000".toCharArray()
        var value = (MAX_AID or aid) xor XOR
        var index = out.lastIndex
        while (value > 0) {
            out[index--] = ALPHABET[(value % 58).toInt()]
            value /= 58
        }
        out[3] = out[9].also { out[9] = out[3] }
        out[4] = out[7].also { out[7] = out[4] }
        return out.concatToString()
    }

    fun toAid(bvid: String): Long? {
        if (bvid.length != 12 || !bvid.startsWith("BV1")) return null
        val code = bvid.toCharArray()
        code[3] = code[9].also { code[9] = code[3] }
        code[4] = code[7].also { code[7] = code[4] }
        var value = 0L
        for (index in 3..code.lastIndex) {
            val digit = ALPHABET.indexOf(code[index])
            if (digit < 0) return null
            value = value * 58 + digit
        }
        return (value and (MAX_AID - 1)) xor XOR
    }

    /**
     * 很早的安卓版把分 P 编进了编号：av 号乘一万，再加第几 P。同步来的老歌单里还有这种歌。
     *
     * 真正的 av 号要么不超过 31 位，要么在 10^14 以上，落在中间的只可能是这种编号
     */
    fun legacy(bvid: String): Pair<String, Int>? {
        val number = toAid(bvid)?.takeIf { it in FIRST_LEGACY..<FIRST_LONG_AID } ?: return null
        val page = (number % LEGACY_PAGES).toInt().takeIf { it > 0 } ?: return null
        return fromAid(number / LEGACY_PAGES) to page
    }
}

/** 实际拿到的是哪一档，按标签和码率认，界线和安卓一致 */
private fun BiliAudioStreamInfo.toQuality(): AudioQuality = when {
    qualityTag == "dolby" -> AudioQuality.DOLBY
    qualityTag == "hires" -> AudioQuality.HIRES
    bitrateKbps >= BiliQuality.LOSSLESS.minBitrateKbps -> AudioQuality.LOSSLESS
    bitrateKbps >= BiliQuality.HIGH.minBitrateKbps -> AudioQuality.HIGH
    bitrateKbps >= BiliQuality.MEDIUM.minBitrateKbps -> AudioQuality.STANDARD
    else -> AudioQuality.LOW
}

internal fun JsonObject.requireBiliOk(label: String): JsonObject {
    val code = int("code") ?: -1
    if (code == 0) return this
    val kind = when (code) {
        -101, -111 -> ErrorKind.LOGIN_REQUIRED
        -352, -412, -509, -799 -> ErrorKind.RATE_LIMITED
        -404, 62002, 62004, 62012, -403, 12002, 12006, 12061 -> ErrorKind.UNAVAILABLE
        else -> ErrorKind.BAD_RESPONSE
    }
    throw NeriException(kind, "bilibili $label: code=$code ${string("message").orEmpty()}")
}

private val HTML_TAG = Regex("<[^>]*>")

internal fun plainText(raw: String?): String = raw.orEmpty().replace(HTML_TAG, "")
    .replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
    .replace("&nbsp;", " ").replace("&amp;", "&").trim()

/** `4:05` 或 `1:02:03` 转成秒 */
internal fun parseClock(text: String?): Long =
    text.orEmpty().split(':').fold(0L) { total, part -> total * 60 + (part.trim().toLongOrNull() ?: 0L) }
