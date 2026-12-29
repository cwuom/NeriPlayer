package moe.ouom.neriplayer.platform.bilibili.api.client

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.core.api.bili/BiliClient
 * Updated: 2025/08/14
 */

import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.bilibili.collection.BiliWatchLaterItem
import moe.ouom.neriplayer.data.model.bilibili.collection.BiliWatchLaterPage
import moe.ouom.neriplayer.data.model.bilibili.collection.CollectionArchiveItem
import moe.ouom.neriplayer.data.model.bilibili.collection.CollectionArchivePage
import moe.ouom.neriplayer.data.model.bilibili.collection.CollectionMeta
import moe.ouom.neriplayer.data.model.bilibili.collection.FavFolder
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceId
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceItem
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourcePage
import moe.ouom.neriplayer.data.model.bilibili.collection.SeriesArchivePage
import moe.ouom.neriplayer.data.model.bilibili.music.BiliMusicHotVideo
import moe.ouom.neriplayer.data.model.bilibili.music.BiliMusicRankPeriod
import moe.ouom.neriplayer.data.model.bilibili.music.BiliMusicRankSong
import moe.ouom.neriplayer.data.model.bilibili.playback.BiliAudioStreamInfo
import moe.ouom.neriplayer.data.model.bilibili.playback.BiliPlayHistoryTarget
import moe.ouom.neriplayer.data.model.bilibili.playback.DashStream
import moe.ouom.neriplayer.data.model.bilibili.playback.DolbyAudio
import moe.ouom.neriplayer.data.model.bilibili.playback.Durl
import moe.ouom.neriplayer.data.model.bilibili.playback.FlacAudio
import moe.ouom.neriplayer.data.model.bilibili.playback.PlayInfo
import moe.ouom.neriplayer.data.model.bilibili.playback.PlayOptions
import moe.ouom.neriplayer.data.model.bilibili.search.SearchUploaderPage
import moe.ouom.neriplayer.data.model.bilibili.search.SearchVideoItem
import moe.ouom.neriplayer.data.model.bilibili.search.SearchVideoPage
import moe.ouom.neriplayer.data.model.bilibili.uploader.UploaderContentPage
import moe.ouom.neriplayer.data.model.bilibili.uploader.UploaderProfile
import moe.ouom.neriplayer.data.model.bilibili.uploader.UploaderVideoPage
import moe.ouom.neriplayer.data.model.bilibili.video.UgcSeason
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.bilibili.video.VideoPage
import moe.ouom.neriplayer.data.model.bilibili.video.VideoStats
import moe.ouom.neriplayer.network.http.logHttpDiagnostics
import moe.ouom.neriplayer.network.proxy.DynamicProxySelector
import moe.ouom.neriplayer.network.proxy.NetworkDns
import moe.ouom.neriplayer.platform.bilibili.api.auth.BiliCookieSession
import moe.ouom.neriplayer.platform.bilibili.api.auth.BiliCookieSource
import moe.ouom.neriplayer.platform.bilibili.api.auth.biliLoginAccountMid
import moe.ouom.neriplayer.platform.bilibili.api.comment.BiliCommentApi
import moe.ouom.neriplayer.platform.bilibili.api.favorite.BiliFavoriteApi
import moe.ouom.neriplayer.platform.bilibili.api.history.BiliHistoryApi
import moe.ouom.neriplayer.platform.bilibili.api.http.BILI_WEB_REFERER
import moe.ouom.neriplayer.platform.bilibili.api.http.BILI_WEB_USER_AGENT
import moe.ouom.neriplayer.platform.bilibili.api.parser.parseBiliSeriesArchivePage
import moe.ouom.neriplayer.platform.bilibili.api.parser.parseBiliUploaderContentPage
import moe.ouom.neriplayer.platform.bilibili.api.parser.parseBiliUploaderProfile
import moe.ouom.neriplayer.platform.bilibili.api.parser.parseBiliUploaderVideoPage
import moe.ouom.neriplayer.platform.bilibili.api.search.plainBiliSearchText
import moe.ouom.neriplayer.platform.bilibili.api.stream.prioritizeBiliStreamUrls
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

/**
 * B 站 Web 端 API 客户端
 */
class BiliClient(
    private val cookieRepo: BiliCookieSource,
    client: OkHttpClient? = null
) {

    companion object {
        private const val TAG = "NERI-BiliClient"

        // 官方接口 / WBI
        private const val BASE_PLAY_URL = "https://api.bilibili.com/x/player/wbi/playurl"
        private const val NAV_URL = "https://api.bilibili.com/x/web-interface/nav"
        private const val WEB_TICKET_URL =
            "https://api.bilibili.com/bapis/bilibili.api.ticket.v1.Ticket/GenWebTicket"

        // 基础信息 (WBI 可用)
        private const val VIEW_URL = "https://api.bilibili.com/x/web-interface/wbi/view"

        // 搜索 (WBI)
        private const val SEARCH_TYPE_URL = "https://api.bilibili.com/x/web-interface/wbi/search/type"

        // 点赞近况
        private const val HAS_LIKE_URL = "https://api.bilibili.com/x/web-interface/archive/has/like"

        // 收藏夹
        private const val FAV_FOLDER_CREATED_LIST_ALL = "https://api.bilibili.com/x/v3/fav/folder/created/list-all"
        private const val FAV_FOLDER_CREATED_LIST = "https://api.bilibili.com/x/v3/fav/folder/created/list"
        private const val FAV_FOLDER_COLLECTED_LIST = "https://api.bilibili.com/x/v3/fav/folder/collected/list"
        private const val FAV_FOLDER_INFO = "https://api.bilibili.com/x/v3/fav/folder/info"
        private const val FAV_RESOURCE_LIST = "https://api.bilibili.com/x/v3/fav/resource/list"
        private const val FAV_RESOURCE_IDS = "https://api.bilibili.com/x/v3/fav/resource/ids"
        private const val COLLECTION_ARCHIVES_URL = "https://api.bilibili.com/x/polymer/web-space/seasons_archives_list"
        private const val SPACE_ACC_INFO_URL = "https://api.bilibili.com/x/space/wbi/acc/info"
        private const val SPACE_ARCHIVES_URL = "https://api.bilibili.com/x/space/wbi/arc/search"
        private const val SPACE_SEASONS_SERIES_URL =
            "https://api.bilibili.com/x/polymer/web-space/seasons_series_list"
        private const val SERIES_ARCHIVES_URL = "https://api.bilibili.com/x/series/archives"
        private const val WATCH_LATER_URL = "https://api.bilibili.com/x/v2/history/toview/web"
        private const val PAGELIST_URL = "https://api.bilibili.com/x/player/pagelist"
        private const val PLAYER_WBI_V2_URL = "https://api.bilibili.com/x/player/wbi/v2"
        private const val MUSIC_RANK_PERIOD_URL =
            "https://api.bilibili.com/x/copyright-music-publicity/toplist/all_period"
        private const val MUSIC_RANK_SONGS_URL =
            "https://api.bilibili.com/x/copyright-music-publicity/toplist/music_list"
        /**
         * 音乐分区热门视频榜。
         *
         * 注意：Web 端 `x/web-interface/ranking/v2?rid=3` 的分区榜已停止更新
         * （实测数据冻结在 2025-04），必须改用移动端分区榜接口。
         */
        private const val MUSIC_HOT_RANK_URL = "https://app.bilibili.com/x/v2/rank/region"
        private const val MUSIC_ZONE_RID = 3

        /** 移动端分区榜单页上限（实测 ps=100 可一次取回 100 条） */
        private const val MUSIC_HOT_RANK_PAGE_SIZE = 100

        /** 默认 UA (Web) */
        private const val DEFAULT_WEB_UA = BILI_WEB_USER_AGENT

        /** WebTicket 接口 UA */
        private const val WEB_TICKET_UA =
            "Mozilla/5.0 (X11; Linux x86_64; rv:109.0) Gecko/20100101 Firefox/115.0"

        /** 默认 Referer */
        private const val REFERER = BILI_WEB_REFERER

        /** Wbi mixin 索引表 */
        private val MIXIN_INDEX = intArrayOf(
            46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
            27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
            37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
            22, 25, 54, 21, 56, 62, 6, 63, 57, 20, 34, 52, 59, 11, 36, 44
        )

        /** Wbi key 缓存时间 */
        private const val WBI_CACHE_MS = 10 * 60 * 1000L

        /** 空音轨结果的重试次数 */
        private const val EMPTY_AUDIO_RETRY_COUNT = 3

        /** 空音轨结果的重试基础等待 */
        private const val EMPTY_AUDIO_RETRY_DELAY_MS = 250L

        /** 收藏夹接口最大稳定分页尺寸 */
        private const val FAV_FOLDER_PAGE_SIZE = 20

        /** 收藏夹内容接口文档定义的最大分页尺寸 */
        private const val FAV_CONTENT_PAGE_SIZE = 20

        /** 稍后再看接口分页尺寸, 与 Web 端一致 */
        private const val WATCH_LATER_PAGE_SIZE = 20

        /** 合集内容接口默认分页尺寸 */
        private const val COLLECTION_ARCHIVE_PAGE_SIZE = 30

        /** UP 主投稿接口默认分页尺寸 */
        private const val UPLOADER_VIDEO_PAGE_SIZE = 30

        /** UP 主合集和系列接口默认分页尺寸 */
        private const val UPLOADER_CONTENT_PAGE_SIZE = 20

        /** 控制 B 站分页接口并发, 连续并发翻页容易触发 412 风控 */
        private const val MAX_PARALLEL_PAGE_REQUESTS = 3

        /** 分页批次之间的间隔 */
        private const val PAGE_CHUNK_GAP_MS = 250L

        /** B 站风控拦截请求时返回的 HTTP 状态码 */
        private const val HTTP_RISK_CONTROL = 412
        private const val BUSINESS_RISK_CONTROL = -412

        /** WebTicket HMAC key */
        private const val WEB_TICKET_KEY = "XgwSnGZ1p"

        /** CC 字幕文件体积不稳定，单独限制整次调用的耗时 */
        private const val SUBTITLE_CALL_TIMEOUT_MS = 10_000L
    }

    private val http: OkHttpClient = client ?: OkHttpClient.Builder()
        .logHttpDiagnostics("bili")
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .dns(NetworkDns)
        .proxySelector(DynamicProxySelector)
        .build()

    private val cookieSession = BiliCookieSession(cookieRepo, http)
    private val comments = BiliCommentApi(cookieRepo, cookieSession, http)
    private val history = BiliHistoryApi(cookieRepo, http)
    internal val favorites = BiliFavoriteApi(cookieRepo, http)
    // 字幕 CDN 直接返回文件内容, 关闭重定向避免 Cookie 被带到其他主机
    private val subtitleHttp: OkHttpClient = http.newBuilder()
        .callTimeout(SUBTITLE_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private data class FavFolderListResult(
        val count: Int,
        val folders: List<FavFolder>
    )

    // 对外 API //

    /**
     * 通过 bvid + cid 获取取流信息
     */
    suspend fun getPlayInfoByBvid(
        bvid: String,
        cid: Long,
        opts: PlayOptions = PlayOptions()
    ): PlayInfo = withContext(Dispatchers.IO) {
        val params = mutableMapOf<String, String>().apply {
            put("bvid", bvid)
            put("cid", cid.toString())
            putCommonParams(opts)
        }
        requestPlayUrl(params)
    }

    /**
     * 通过 avid + cid 获取取流信息
     */
    suspend fun getPlayInfoByAvid(
        avid: Long,
        cid: Long,
        opts: PlayOptions = PlayOptions()
    ): PlayInfo = withContext(Dispatchers.IO) {
        val params = mutableMapOf<String, String>().apply {
            put("avid", avid.toString())
            put("cid", cid.toString())
            putCommonParams(opts)
        }
        requestPlayUrl(params)
    }

    // 直接拿所有可用音频流 并映射为统一结构
    suspend fun getAllAudioStreams(
        bvid: String,
        cid: Long,
        opts: PlayOptions = PlayOptions()
    ): List<BiliAudioStreamInfo> {
        var lastInfo: PlayInfo? = null
        repeat(EMPTY_AUDIO_RETRY_COUNT) { attempt ->
            val info = getPlayInfoByBvid(bvid, cid, opts)
            lastInfo = info
            val streams = info.toAudioStreamInfos()
            if (streams.isNotEmpty() || !info.shouldRetryEmptyAudioFetch()) {
                if (streams.isNotEmpty()) return streams
                return info.toProgressiveFallbackStreamInfos()
            }
            if (attempt < EMPTY_AUDIO_RETRY_COUNT - 1) {
                NPLogger.w(
                    TAG,
                    "Play info returned empty audio list, retrying (${attempt + 1}/$EMPTY_AUDIO_RETRY_COUNT): bvid=$bvid cid=$cid"
                )
                delay((EMPTY_AUDIO_RETRY_DELAY_MS * (attempt + 1)).milliseconds)
            }
        }
        val html5Info = getPlayInfoByBvid(bvid, cid, buildHtml5FallbackOptions(opts))
        val html5Streams = html5Info.toProgressiveFallbackStreamInfos()
        if (html5Streams.isNotEmpty()) {
            NPLogger.w(
                TAG,
                "Play info returned empty DASH audio, fallback to html5/mp4: bvid=$bvid cid=$cid"
            )
            return html5Streams
        }
        return lastInfo?.toProgressiveFallbackStreamInfos().orEmpty().also { NPLogger.w(TAG, "No DASH or html5 audio, progressive=${it.size}: bvid=$bvid cid=$cid") }
    }

    // 视频基础信息 //

    suspend fun getVideoBasicInfoByBvid(bvid: String): VideoBasicInfo =
        fetchVideoBasicInfo(mapOf("bvid" to bvid))

    suspend fun getVideoBasicInfoByAvid(avid: Long): VideoBasicInfo =
        fetchVideoBasicInfo(mapOf("aid" to avid.toString()))

    private suspend fun fetchVideoBasicInfo(params: Map<String, String>): VideoBasicInfo =
        withContext(Dispatchers.IO) {
            // 优先 WBI 版本
            val jo = getJsonWbi(VIEW_URL, params)
            val data = jo.optJSONObject("data") ?: JSONObject()

            val aid = data.optLong("aid")
            val bvid = data.optString("bvid")
            val title = data.optString("title")
            val picRaw = data.optString("pic")
            val cover = ensureHttps(picRaw)

            // desc_v2 优先, 回落 desc
            val descV2 = data.optJSONArray("desc_v2")
            val desc = if (descV2 != null && descV2.length() > 0) {
                buildString {
                    for (i in 0 until descV2.length()) {
                        val item = descV2.optJSONObject(i)
                        if (item != null) {
                            val t = item.optString("raw_text")
                            if (t.isNotBlank()) {
                                if (isNotEmpty()) append('\n')
                                append(t)
                            }
                        }
                    }
                }
            } else data.optString("desc", "")

            val durationSec = data.optInt("duration", 0)

            val owner = data.optJSONObject("owner") ?: JSONObject()
            val ownerMid = owner.optLong("mid")
            val ownerName = owner.optString("name")
            val ownerFace = ensureHttps(owner.optString("face"))

            val stat = data.optJSONObject("stat") ?: JSONObject()
            val stats = VideoStats(
                view = stat.optLong("view"),
                danmaku = stat.optLong("danmaku"),
                reply = stat.optLong("reply"),
                favorite = stat.optLong("favorite"),
                coin = stat.optLong("coin"),
                share = stat.optLong("share"),
                like = stat.optLong("like")
            )

            val pagesArr = data.optJSONArray("pages")
            val pages = if (pagesArr != null) {
                val out = ArrayList<VideoPage>(pagesArr.length())
                for (i in 0 until pagesArr.length()) {
                    val p = pagesArr.optJSONObject(i) ?: continue
                    val dim = p.optJSONObject("dimension") ?: JSONObject()
                    out += VideoPage(
                        cid = p.optLong("cid"),
                        page = p.optInt("page"),
                        part = p.optString("part"),
                        durationSec = p.optInt("duration"),
                        width = dim.optInt("width"),
                        height = dim.optInt("height")
                    )
                }
                out
            } else emptyList()

            val ugcSeason = data.optJSONObject("ugc_season")
                ?.let { season ->
                    val seasonId = season.optLong("id", season.optLong("season_id"))
                    seasonId.takeIf { it > 0L }?.let {
                        UgcSeason(
                            id = it,
                            mid = season.optLong("mid"),
                            title = season.optString("title")
                        )
                    }
                }

            VideoBasicInfo(
                aid = aid,
                bvid = bvid,
                title = title,
                coverUrl = cover,
                desc = desc,
                durationSec = durationSec,
                ownerMid = ownerMid,
                ownerName = ownerName,
                ownerFace = ownerFace,
                stats = stats,
                pages = pages,
                ugcSeason = ugcSeason
            )
        }

    suspend fun getVideoStatsByBvid(bvid: String): VideoStats =
        getVideoBasicInfoByBvid(bvid).stats

    suspend fun getVideoStatsByAvid(avid: Long): VideoStats =
        getVideoBasicInfoByAvid(avid).stats

    // 搜索 //

    suspend fun searchMusicVideos(keyword: String, page: Int = 1): SearchVideoPage =
        searchVideos(keyword = keyword, page = page, tids = MUSIC_ZONE_RID)

    suspend fun searchVideos(
        keyword: String,
        page: Int = 1,
        order: String = "totalrank", // 综合 / 最新 / 等
        duration: Int = 0,           // 0=全部; 1:<10m; 2:10-30m; 3:30-60m; 4:>60m
        tids: Int = 0                // 0=全部; 否则传分区 tid
    ): SearchVideoPage = withContext(Dispatchers.IO) {
        val params = mutableMapOf(
            "search_type" to "video",
            "keyword" to keyword,
            "order" to order,
            "duration" to duration.toString(),
            "tids" to tids.toString(),
            "page" to page.toString()
        )
        val data = getJsonWbi(SEARCH_TYPE_URL, params).requireSuccessfulData("video search")
        val itemsArr = data.optJSONArray("result") ?: JSONArray()
        val items = ArrayList<SearchVideoItem>(itemsArr.length())
        for (i in 0 until itemsArr.length()) {
            val it = itemsArr.optJSONObject(i) ?: continue
            if (it.optString("type") != "video") continue
            val aid = it.optLong("aid")
            val bvid = it.searchString("bvid").ifBlank { BiliVideoIdCodec.aidToBvid(aid) }
            val titleHtml = it.searchString("title")
            val titlePlain = plainBiliSearchText(titleHtml)
            if (aid <= 0L || titlePlain.isBlank()) continue
            val author = plainBiliSearchText(it.searchString("author"))
            val mid = it.optLong("mid")
            val cover = normalizeCoverUrl(it.searchString("pic"))
            val durationSec = parseDurationToSeconds(it.optString("duration"))
            val play = it.optLongOrNull("play")
            val pubdate = it.optLongOrNull("pubdate")
            val danmaku = it.optLongOrNull("video_review") ?: it.optLongOrNull("danmaku")

            items += SearchVideoItem(
                aid = aid,
                bvid = bvid,
                titleHtml = titleHtml,
                titlePlain = titlePlain,
                author = author,
                mid = mid,
                coverUrl = cover,
                durationSec = durationSec,
                play = play,
                pubdate = pubdate,
                danmaku = danmaku
            )
        }
        SearchVideoPage(
            page = data.optInt("page", page),
            pageSize = data.optInt("pagesize", items.size),
            numResults = data.optInt("numResults", items.size),
            numPages = data.optInt("numPages", 1),
            items = items
        )
    }

    suspend fun searchUploaders(keyword: String, page: Int = 1): SearchUploaderPage =
        withContext(Dispatchers.IO) {
            val data = getJsonWbi(
                SEARCH_TYPE_URL,
                mapOf("search_type" to "bili_user", "keyword" to keyword, "page" to page.toString())
            ).requireSuccessfulData("uploader search")
            val results = data.optJSONArray("result") ?: JSONArray()
            val uploaders = buildList {
                for (index in 0 until results.length()) {
                    val item = results.optJSONObject(index) ?: continue
                    if (item.optString("type") != "bili_user") continue
                    val mid = item.optLong("mid")
                    val name = plainBiliSearchText(item.searchString("uname"))
                    if (mid <= 0L || name.isBlank()) continue
                    add(
                        UploaderProfile(
                            mid = mid,
                            name = name,
                            faceUrl = normalizeCoverUrl(item.searchString("upic")),
                            sign = plainBiliSearchText(item.searchString("usign")),
                            topPhotoUrl = ""
                        )
                    )
                }
            }
            SearchUploaderPage(
                page = data.optInt("page", page),
                numPages = data.optInt("numPages", 1),
                items = uploaders
            )
        }

    private fun JSONObject.searchString(key: String): String = (opt(key) as? String).orEmpty()

    // UP 主空间 //

    suspend fun getUploaderProfile(mid: Long): UploaderProfile = withContext(Dispatchers.IO) {
        require(mid > 0L) { "Uploader mid must be positive" }
        val data = getJsonWbi(
            SPACE_ACC_INFO_URL,
            mapOf(
                "mid" to mid.toString(),
                "platform" to "web",
                "web_location" to "1550101"
            )
        ).requireSuccessfulData("uploader profile")
        parseBiliUploaderProfile(data, fallbackMid = mid)
    }

    suspend fun getUploaderVideos(
        mid: Long,
        page: Int = 1,
        pageSize: Int = UPLOADER_VIDEO_PAGE_SIZE,
        order: String = "pubdate"
    ): UploaderVideoPage = withContext(Dispatchers.IO) {
        require(mid > 0L) { "Uploader mid must be positive" }
        val resolvedPage = page.coerceAtLeast(1)
        val resolvedPageSize = pageSize.coerceIn(1, UPLOADER_VIDEO_PAGE_SIZE)
        val data = getJsonWbi(
            SPACE_ARCHIVES_URL,
            mapOf(
                "mid" to mid.toString(),
                "pn" to resolvedPage.toString(),
                "ps" to resolvedPageSize.toString(),
                "order" to order
            )
        ).requireSuccessfulData("uploader videos")
        parseBiliUploaderVideoPage(
            data = data,
            requestedPage = resolvedPage,
            requestedPageSize = resolvedPageSize,
            fallbackMid = mid
        )
    }

    suspend fun getUploaderContents(
        mid: Long,
        page: Int = 1,
        pageSize: Int = UPLOADER_CONTENT_PAGE_SIZE
    ): UploaderContentPage = withContext(Dispatchers.IO) {
        require(mid > 0L) { "Uploader mid must be positive" }
        val resolvedPage = page.coerceAtLeast(1)
        val resolvedPageSize = pageSize.coerceIn(1, UPLOADER_CONTENT_PAGE_SIZE)
        val data = getJsonWbi(
            SPACE_SEASONS_SERIES_URL,
            mapOf(
                "mid" to mid.toString(),
                "page_num" to resolvedPage.toString(),
                "page_size" to resolvedPageSize.toString(),
                "web_location" to "333.999"
            )
        ).requireSuccessfulData("uploader collections and series")
        parseBiliUploaderContentPage(
            data = data,
            requestedPage = resolvedPage,
            requestedPageSize = resolvedPageSize,
            fallbackMid = mid
        )
    }

    suspend fun getSeriesArchives(
        mid: Long,
        seriesId: Long,
        page: Int = 1,
        pageSize: Int = COLLECTION_ARCHIVE_PAGE_SIZE,
        sort: String = "desc"
    ): SeriesArchivePage = withContext(Dispatchers.IO) {
        require(mid > 0L) { "Uploader mid must be positive" }
        require(seriesId > 0L) { "Series id must be positive" }
        val resolvedPage = page.coerceAtLeast(1)
        val resolvedPageSize = pageSize.coerceIn(1, COLLECTION_ARCHIVE_PAGE_SIZE)
        val data = getJson(
            SERIES_ARCHIVES_URL,
            mapOf(
                "mid" to mid.toString(),
                "series_id" to seriesId.toString(),
                "only_normal" to "true",
                "sort" to sort,
                "pn" to resolvedPage.toString(),
                "ps" to resolvedPageSize.toString()
            )
        ).requireSuccessfulData("series archives")
        parseBiliSeriesArchivePage(
            data = data,
            requestedPage = resolvedPage,
            requestedPageSize = resolvedPageSize
        )
    }

    suspend fun getAllSeriesArchives(mid: Long, seriesId: Long): List<CollectionArchiveItem> =
        withContext(Dispatchers.IO) {
            val firstPage = getSeriesArchives(mid = mid, seriesId = seriesId, page = 1)
            if (!firstPage.hasMore || firstPage.total <= firstPage.items.size) {
                return@withContext firstPage.items
            }

            val totalPages = (
                firstPage.total + COLLECTION_ARCHIVE_PAGE_SIZE - 1
                ) / COLLECTION_ARCHIVE_PAGE_SIZE
            val restPages = fetchPagesInChunks(2..totalPages) { page ->
                getSeriesArchives(
                    mid = mid,
                    seriesId = seriesId,
                    page = page,
                    pageSize = COLLECTION_ARCHIVE_PAGE_SIZE
                ).items
            }
            (firstPage.items + restPages.items)
                .distinctBy { it.bvid.ifBlank { it.aid.toString() } }
        }

    // 点赞近况 //

    suspend fun hasLikedRecentlyByBvid(bvid: String): Boolean =
        queryHasLike(mapOf("bvid" to bvid))

    suspend fun hasLikedRecentlyByAvid(avid: Long): Boolean =
        queryHasLike(mapOf("aid" to avid.toString()))

    private suspend fun queryHasLike(params: Map<String, String>): Boolean =
        withContext(Dispatchers.IO) {
            val jo = getJson(HAS_LIKE_URL, params)
            // {"code":0,"message":"0","ttl":1,"data":1}  => 1 代表近期点过赞
            jo.optInt("code", -1) == 0 && (jo.optInt("data", 0) == 1)
        }

    // 收藏夹 //

    /** 获取指定用户创建的所有收藏夹 (公开 + 登录可见私密) */
    suspend fun getUserCreatedFavFolders(upMid: Long): List<FavFolder> =
        getUserCreatedFavFoldersResult(upMid).items

    /** 同上, 并报告是否有分页没拿到; 整个列表都被拒绝时抛出 */
    suspend fun getUserCreatedFavFoldersResult(upMid: Long): BiliPagedItems<FavFolder> =
        withContext(Dispatchers.IO) {
            val listAll = fetchCreatedFavFoldersListAll(upMid)
            if (listAll.count <= listAll.folders.size) {
                return@withContext BiliPagedItems(listAll.folders)
            }

            val paged = fetchCreatedFavFoldersByPage(upMid, listAll.count)
            paged.copy(items = mergeFavFolders(listAll.folders, paged.items))
        }

    /**
     * 获取用户收藏/订阅的他人收藏夹, platform=web 时 B 站也会混入已收藏的视频合集
     *
     * 默认有几个给几个。[requireAll] 时平台拒绝和中途断掉都算失败
     */
    suspend fun getUserCollectedFavFolders(upMid: Long, requireAll: Boolean = false): List<FavFolder> =
        withContext(Dispatchers.IO) {
            fetchCollectedFavFoldersByPage(upMid, requireAll)
        }

    /** 同上, 首页被拒绝时抛出, 读到一半断掉或平台没给数据时说明没读全 */
    suspend fun getUserCollectedFavFoldersResult(upMid: Long): BiliPagedItems<FavFolder> =
        withContext(Dispatchers.IO) { readCollectedFavFolders(upMid) }

    /** 获取收藏夹元信息 */
    suspend fun getFavFolderInfo(mediaId: Long): FavFolder =
        withContext(Dispatchers.IO) {
            val jo = getJson(FAV_FOLDER_INFO, mapOf("media_id" to mediaId.toString()))
            val o = jo.optJSONObject("data") ?: JSONObject()
            val cnt = o.optJSONObject("cnt_info")
            FavFolder(
                mediaId = o.optLong("id"),
                fid = o.optLong("fid"),
                mid = o.optLong("mid"),
                title = o.optString("title"),
                coverUrl = ensureHttps(o.optString("cover")),
                intro = o.optString("intro"),
                count = o.optInt("media_count"),
                likeCount = cnt?.optLong("thumb_up"),
                playCount = cnt?.optLong("play"),
                collectCount = cnt?.optLong("collect"),
                upperName = o.optJSONObject("upper")?.optString("name").orEmpty(),
                attr = o.optInt("attr"),
                state = o.optInt("state"),
                itemType = o.optInt("type", 11)
            )
        }

    /** 获取收藏夹内容明细 (分页) */
    suspend fun getFavFolderContents(
        mediaId: Long,
        page: Int = 1,
        pageSize: Int = 20,
        order: String = "mtime",   // mtime/view/pubtime
        keyword: String? = null,
        tid: Int? = null,          // 视频分区筛选
        scopeType: Int? = null     // 0:当前收藏夹, 1:全部收藏夹
    ): FavResourcePage = withContext(Dispatchers.IO) {
        val params = mutableMapOf(
            "media_id" to mediaId.toString(),
            "pn" to page.toString(),
            "ps" to pageSize.toString(),
            "order" to order,
            "platform" to "web"
        )
        keyword?.let { params["keyword"] = it }
        tid?.let { params["tid"] = it.toString() }
        scopeType?.let { params["type"] = it.toString() }

        val jo = getJson(FAV_RESOURCE_LIST, params)
        val data = jo.requireSuccessfulData("favorite folder contents")
        val info = data.optJSONObject("info") ?: JSONObject()

        val folder = FavFolder(
            mediaId = info.optLong("id"),
            fid = info.optLong("fid"),
            mid = info.optLong("mid"),
            title = info.optString("title"),
            coverUrl = ensureHttps(info.optString("cover")),
            intro = info.optString("intro"),
            count = info.optInt("media_count"),
            likeCount = info.optJSONObject("cnt_info")?.optLong("thumb_up"),
            playCount = info.optJSONObject("cnt_info")?.optLong("play"),
            collectCount = info.optJSONObject("cnt_info")?.optLong("collect"),
            upperName = info.optJSONObject("upper")?.optString("name").orEmpty(),
            attr = info.optInt("attr"),
            state = info.optInt("state"),
            itemType = info.optInt("type", 11)
        )

        val medias = data.optJSONArray("medias") ?: JSONArray()
        val items = ArrayList<FavResourceItem>(medias.length())
        for (i in 0 until medias.length()) {
            val m = medias.optJSONObject(i) ?: continue
            val upper = m.optJSONObject("upper") ?: JSONObject()
            val cnt = m.optJSONObject("cnt_info") ?: JSONObject()
            val bvid = m.optString("bvid").takeIf { it.isNotBlank() }
                ?: m.optString("bv_id").takeIf { it.isNotBlank() }
            items += FavResourceItem(
                type = m.optInt("type"),
                id = m.optLong("id"),
                bvid = bvid,
                title = m.optString("title"),
                coverUrl = ensureHttps(m.optString("cover")),
                intro = m.optString("intro"),
                durationSec = m.optInt("duration"),
                upperMid = upper.optLong("mid"),
                upperName = upper.optString("name"),
                play = cnt.optLongOrNull("play"),
                danmaku = cnt.optLongOrNull("danmaku"),
                favTime = m.optLongOrNull("fav_time")
            )
        }
        // 给了条目却一个都读不懂，不等于空收藏夹
        if (items.isEmpty() && medias.length() > 0) throw IOException("Bili favorite folder contents unreadable")

        FavResourcePage(
            info = folder,
            items = items,
            hasMore = data.optBoolean("has_more", false)
        )
    }

    /**
     * 获取收藏夹内所有内容
     */
    suspend fun getAllFavFolderItems(mediaId: Long): List<FavResourceItem> = withContext(Dispatchers.IO) {
        val firstPage = getFavFolderContents(mediaId, page = 1, pageSize = FAV_CONTENT_PAGE_SIZE)
        collectAllFavFolderItems(mediaId, firstPage).items
    }

    suspend fun getAllFavFolderItems(
        mediaId: Long,
        firstPage: FavResourcePage
    ): List<FavResourceItem> = getAllFavFolderItemsResult(mediaId, firstPage).items

    /** 获取收藏夹内所有内容, 并报告是否有分页没拿到 */
    suspend fun getAllFavFolderItemsResult(
        mediaId: Long,
        firstPage: FavResourcePage
    ): BiliPagedItems<FavResourceItem> = withContext(Dispatchers.IO) {
        collectAllFavFolderItems(mediaId, firstPage)
    }

    private suspend fun collectAllFavFolderItems(
        mediaId: Long,
        firstPage: FavResourcePage
    ): BiliPagedItems<FavResourceItem> {
        if (!firstPage.hasMore) return BiliPagedItems(firstPage.items)
        val loadPage: suspend (Int) -> FavResourcePage = { page ->
            getFavFolderContents(mediaId, page = page, pageSize = FAV_CONTENT_PAGE_SIZE)
        }
        val totalPages = max(1, (firstPage.info.count + FAV_CONTENT_PAGE_SIZE - 1) / FAV_CONTENT_PAGE_SIZE)
        val rest = fetchPagesInChunks(2..totalPages) { page -> listOf(loadPage(page)) }
        val pages = listOf(firstPage) + rest.items
        if (!rest.isComplete) return BiliPagedItems(pages.distinctItems(), rest.missingPages, rest.failure)
        return pages.readPastReportedTotal(nextPage = totalPages + 1, loadPage)
    }

    /** 获取收藏夹内全部条目的编号, 不分页, 平台最多给前 1000 个 */
    suspend fun getFavFolderResourceIds(mediaId: Long): List<FavResourceId> = withContext(Dispatchers.IO) {
        val response = getJson(FAV_RESOURCE_IDS, mapOf("media_id" to mediaId.toString(), "platform" to "web"))
        val data = response.requireSuccessfulArray("favorite folder resource ids")
        // 空收藏夹会明确给出空数组，没给就是没查到
        if (response.optJSONArray("data") == null) throw IOException("Bili favorite folder resource ids missing")
        buildList {
            for (index in 0 until data.length()) {
                val item = data.optJSONObject(index) ?: continue
                val resource = FavResourceId(type = item.optInt("type"), id = item.optLong("id"))
                if (resource.type > 0 && resource.id > 0L) add(resource)
            }
            // 给了条目却一个都读不懂，不等于空收藏夹
            if (isEmpty() && data.length() > 0) throw IOException("Bili favorite folder resource ids unreadable")
        }
    }

    /** 获取合集内容分页 */
    suspend fun getCollectionArchives(
        mid: Long,
        seasonId: Long,
        page: Int = 1,
        pageSize: Int = COLLECTION_ARCHIVE_PAGE_SIZE,
        sortReverse: Boolean = false
    ): CollectionArchivePage = withContext(Dispatchers.IO) {
        val params = mapOf(
            "mid" to mid.toString(),
            "season_id" to seasonId.toString(),
            "sort_reverse" to sortReverse.toString(),
            "page_num" to page.toString(),
            "page_size" to pageSize.toString(),
            "web_location" to "333.999"
        )
        val jo = getJsonWbi(COLLECTION_ARCHIVES_URL, params)
        val data = jo.requireSuccessfulData("collection archives")
        val metaObj = data.optJSONObject("meta") ?: JSONObject()
        val pageObj = data.optJSONObject("page") ?: JSONObject()
        val total = pageObj.optInt("total", metaObj.optInt("total"))
        val meta = CollectionMeta(
            seasonId = metaObj.optLong("season_id", seasonId),
            mid = metaObj.optLong("mid", mid),
            title = metaObj.optString("name"),
            coverUrl = ensureHttps(metaObj.optString("cover")),
            description = metaObj.optString("description"),
            total = total
        )

        val archives = data.optJSONArray("archives") ?: JSONArray()
        val items = ArrayList<CollectionArchiveItem>(archives.length())
        for (i in 0 until archives.length()) {
            val archive = archives.optJSONObject(i) ?: continue
            val stat = archive.optJSONObject("stat") ?: JSONObject()
            items += CollectionArchiveItem(
                aid = archive.optLong("aid"),
                bvid = archive.optString("bvid"),
                title = archive.optString("title"),
                coverUrl = ensureHttps(archive.optString("pic")),
                durationSec = archive.optInt("duration"),
                pubdate = archive.optLongOrNull("pubdate"),
                play = stat.optLongOrNull("view")
            )
        }

        CollectionArchivePage(
            meta = meta,
            items = items,
            hasMore = page * pageSize < total
        )
    }

    /** 获取合集内所有视频 */
    suspend fun getAllCollectionArchives(mid: Long, seasonId: Long): List<CollectionArchiveItem> =
        getAllCollectionArchivesResult(mid, seasonId).items

    /** 获取合集内所有视频, 并报告是否有分页没拿到 */
    suspend fun getAllCollectionArchivesResult(
        mid: Long,
        seasonId: Long
    ): BiliPagedItems<CollectionArchiveItem> = withContext(Dispatchers.IO) {
        val firstPage = getCollectionArchives(mid = mid, seasonId = seasonId, page = 1)
        getAllCollectionArchivesResult(mid = mid, seasonId = seasonId, firstPage = firstPage)
    }

    /** 复用已拉取的合集首页获取全部视频, 并报告是否有分页没拿到 */
    suspend fun getAllCollectionArchivesResult(
        mid: Long,
        seasonId: Long,
        firstPage: CollectionArchivePage
    ): BiliPagedItems<CollectionArchiveItem> = withContext(Dispatchers.IO) {
        val totalCount = firstPage.meta.total
        if (!firstPage.hasMore || totalCount <= firstPage.items.size) {
            return@withContext BiliPagedItems(firstPage.items)
        }

        val totalPages = (totalCount + COLLECTION_ARCHIVE_PAGE_SIZE - 1) / COLLECTION_ARCHIVE_PAGE_SIZE
        val restPages = fetchPagesInChunks(2..totalPages) { page ->
            getCollectionArchives(
                mid = mid,
                seasonId = seasonId,
                page = page,
                pageSize = COLLECTION_ARCHIVE_PAGE_SIZE
            ).items
        }

        restPages.copy(
            items = (firstPage.items + restPages.items)
                .distinctBy { it.bvid.ifBlank { it.aid.toString() } }
        )
    }

    // 稍后再看 //

    /** 当前 Cookie 对应的登录账号 mid, 稍后再看等按账号取数据的接口用它确认归属 */
    fun loginAccountMid(): Long? = biliLoginAccountMid(cookieRepo.getCookiesOnce())

    /** 获取稍后再看分页, 需要登录 */
    suspend fun getWatchLaterPage(
        page: Int = 1,
        pageSize: Int = WATCH_LATER_PAGE_SIZE
    ): BiliWatchLaterPage = withContext(Dispatchers.IO) {
        val jo = getJsonWbi(
            WATCH_LATER_URL,
            mapOf(
                "pn" to page.toString(),
                "ps" to pageSize.toString(),
                "viewed" to "0",
                "key" to "",
                "asc" to "false",
                "need_split" to "true",
                "web_location" to "333.881"
            )
        )
        parseWatchLaterPage(jo.requireSuccessfulData("watch later"))
    }

    /** 获取全部稍后再看, 并报告是否有分页没拿到 */
    suspend fun getAllWatchLaterItemsResult(): BiliPagedItems<BiliWatchLaterItem> =
        withContext(Dispatchers.IO) {
            val firstPage = getWatchLaterPage(page = 1)
            val totalPages = (firstPage.count + WATCH_LATER_PAGE_SIZE - 1) / WATCH_LATER_PAGE_SIZE
            if (totalPages <= 1) return@withContext BiliPagedItems(firstPage.items)

            val restPages = fetchPagesInChunks(2..totalPages) { page ->
                getWatchLaterPage(page = page).items
            }
            restPages.copy(items = (firstPage.items + restPages.items).distinctBy { it.bvid })
        }

    private fun parseWatchLaterPage(data: JSONObject): BiliWatchLaterPage {
        val list = data.optJSONArray("list") ?: JSONArray()
        val items = ArrayList<BiliWatchLaterItem>(list.length())
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            if (o.optBoolean("is_pgc") || o.optBoolean("is_pugv")) continue
            val aid = o.optLong("aid")
            val bvid = o.optString("bvid")
            val title = o.optString("title")
            if (aid <= 0L || bvid.isBlank() || title.isBlank()) continue
            val owner = o.optJSONObject("owner")
            items += BiliWatchLaterItem(
                aid = aid,
                bvid = bvid,
                title = title,
                coverUrl = normalizeCoverUrl(o.optString("pic")),
                durationSec = o.optInt("duration"),
                uploaderMid = owner?.optLong("mid") ?: 0L,
                uploaderName = owner?.optString("name").orEmpty()
            )
        }
        return BiliWatchLaterPage(
            count = data.optInt("count", list.length()).coerceAtLeast(list.length()),
            items = items
        )
    }

    // 内部实现 //

    private suspend fun fetchCreatedFavFoldersListAll(upMid: Long): FavFolderListResult {
        val jo = getJson(
            FAV_FOLDER_CREATED_LIST_ALL,
            mapOf(
                "up_mid" to upMid.toString(),
                "web_location" to "333.1387"
            )
        )
        return parseFavFolderListResult(jo.requireSuccessfulData("created folders"))
    }

    private suspend fun fetchCreatedFavFoldersByPage(
        upMid: Long,
        expectedCount: Int
    ): BiliPagedItems<FavFolder> {
        val totalPages = max(1, (expectedCount + FAV_FOLDER_PAGE_SIZE - 1) / FAV_FOLDER_PAGE_SIZE)
        return fetchPagesInChunks(1..totalPages) { page ->
            val jo = getJson(
                FAV_FOLDER_CREATED_LIST,
                mapOf(
                    "up_mid" to upMid.toString(),
                    "pn" to page.toString(),
                    "ps" to FAV_FOLDER_PAGE_SIZE.toString(),
                    "web_location" to "333.1387"
                )
            )
            parseFavFolderListResult(jo.requireSuccessfulData("created folders")).folders
        }
    }

    private suspend fun requestCollectedFavFolders(upMid: Long, page: Int): JSONObject = getJson(
        FAV_FOLDER_COLLECTED_LIST,
        mapOf(
            "up_mid" to upMid.toString(),
            "pn" to page.toString(),
            "ps" to FAV_FOLDER_PAGE_SIZE.toString(),
            "platform" to "web"
        )
    )

    private suspend fun readCollectedFavFolders(upMid: Long): BiliPagedItems<FavFolder> {
        val folders = ArrayList<FavFolder>()
        fun readSoFar(missingPages: Int, failure: Throwable? = null) =
            BiliPagedItems(folders.distinctBy { "${it.itemType}:${it.mediaId}" }, missingPages, failure)
        var expectedCount = 0
        var page = 1
        while (true) {
            val response = try {
                requestCollectedFavFolders(upMid, page).also { it.requireSuccessfulData("collected folders") }
            } catch (error: IOException) {
                if (page == 1) throw error
                return readSoFar(missingPages = 1, failure = error)
            }
            val data = response.optJSONObject("data") ?: return readSoFar(missingPages = 1)
            val result = parseFavFolderListResult(data)
            folders += result.folders
            expectedCount = max(expectedCount, result.count)
            // 总数可能一直比列表多，正常返回的空页就是到底了
            if (result.folders.isEmpty() || folders.size >= expectedCount) return readSoFar(missingPages = 0)
            page += 1
        }
    }

    private suspend fun fetchCollectedFavFoldersByPage(upMid: Long, requireAll: Boolean): List<FavFolder> {
        val out = ArrayList<FavFolder>()
        var page = 1
        var expectedCount = Int.MAX_VALUE

        while (out.size < expectedCount) {
            val jo = requestCollectedFavFolders(upMid, page)
            val data = if (requireAll) jo.requireSuccessfulData("collected folders") else jo.optJSONObject("data")
            val result = parseFavFolderListResult(data ?: JSONObject())
            // 后面的页可能不带总数，之前说过的还算数
            val known = expectedCount.takeIf { requireAll && it != Int.MAX_VALUE }
            expectedCount = result.count.takeIf { it > 0 } ?: known ?: (out.size + result.folders.size)
            if (result.folders.isEmpty()) {
                if (requireAll && out.size < expectedCount) throw IOException("Bili collected folders stopped at ${out.size} of $expectedCount")
                break
            }

            out += result.folders
            page += 1
        }

        val unique = out.distinctBy { "${it.itemType}:${it.mediaId}" }
        NPLogger.d(TAG, "Collected folders fetched: pages=${page - 1}, expected=$expectedCount, received=${out.size}, unique=${unique.size}")
        return unique
    }

    private fun parseFavFolderListResult(data: JSONObject): FavFolderListResult {
        val list = data.optJSONArray("list") ?: JSONArray()
        val out = ArrayList<FavFolder>(list.length())
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            out += parseFavFolder(item)
        }
        return FavFolderListResult(
            count = data.optInt("count", out.size),
            folders = out
        )
    }

    private fun parseFavFolder(o: JSONObject): FavFolder {
        val cnt = o.optJSONObject("cnt_info")
        val upper = o.optJSONObject("upper")
        val collectionId = o.optLong("season_id", o.optLong("series_id", 0L))
        val mediaId = o.optLong("id", collectionId)
        val fallbackType = if (collectionId != 0L) 21 else 11
        return FavFolder(
            mediaId = mediaId,
            fid = o.optLong("fid", collectionId),
            mid = o.optLong("mid").takeIf { it != 0L } ?: upper?.optLong("mid") ?: 0L,
            title = o.optString("title").ifBlank { o.optString("name") },
            coverUrl = ensureHttps(o.optString("cover")),
            intro = o.optString("intro", o.optString("description")),
            count = o.optInt("media_count", o.optInt("total")),
            likeCount = cnt?.optLong("thumb_up"),
            playCount = cnt?.optLong("play"),
            collectCount = cnt?.optLong("collect"),
            upperName = upper?.optString("name").orEmpty(),
            attr = o.optInt("attr"),
            state = o.optInt("state"),
            itemType = o.optInt("type", fallbackType)
        )
    }

    private fun mergeFavFolders(
        primary: List<FavFolder>,
        fallback: List<FavFolder>
    ): List<FavFolder> {
        return (primary + fallback)
            .filter { it.mediaId != 0L && it.title.isNotBlank() }
            .distinctBy { it.mediaId }
    }

    private suspend fun <T> fetchPagesInChunks(
        pages: IntRange,
        fetch: suspend (Int) -> List<T>
    ): BiliPagedItems<T> = coroutineScope {
        val items = ArrayList<T>()
        var missingPages = 0
        var failure: Throwable? = null
        for ((index, chunk) in pages.chunked(MAX_PARALLEL_PAGE_REQUESTS).withIndex()) {
            if (index > 0) delay(PAGE_CHUNK_GAP_MS.milliseconds)
            val results = chunk.map { page -> async { fetchPage(page, fetch) } }.awaitAll()
            for (result in results) {
                val pageItems = result.getOrNull()
                if (pageItems == null) missingPages += 1 else items += pageItems
            }
            val riskControl = results.firstNotNullOfOrNull { result -> result.exceptionOrNull()?.takeIf { it.isRiskControl() } }
            failure = riskControl ?: failure ?: results.firstNotNullOfOrNull { it.exceptionOrNull() }
            if (riskControl != null) {
                val skippedPages = pages.last - chunk.last()
                NPLogger.w(TAG, "Bili paged fetch hit risk control, skip remaining $skippedPages pages")
                missingPages += skippedPages
                break
            }
        }
        NPLogger.d(TAG, "Bili paged fetch finished: pages=${pages.first}..${pages.last}, items=${items.size}, missingPages=$missingPages")
        BiliPagedItems(items, missingPages, failure)
    }

    private suspend fun <T> fetchPage(page: Int, fetch: suspend (Int) -> List<T>): Result<List<T>> =
        runCatching { fetch(page) }.onFailure { error ->
            NPLogger.e(TAG, "Failed to fetch Bili page $page", error)
        }

    private fun Throwable.isRiskControl(): Boolean =
        (this is BiliHttpStatusException && statusCode == HTTP_RISK_CONTROL) ||
            (this is BiliBusinessException && code == BUSINESS_RISK_CONTROL)

    private fun MutableMap<String, String>.putCommonParams(opts: PlayOptions) {
        opts.qn?.let { put("qn", it.toString()) }
        put("fnval", opts.fnval.toString())
        put("fnver", opts.fnver.toString())
        put("fourk", opts.fourk.toString())
        put("otype", "json")
        put("platform", opts.platform)
        opts.highQuality?.let { put("high_quality", it.toString()) }
        opts.tryLook?.let { put("try_look", it.toString()) }
        opts.session?.let { put("session", it) }
        opts.gaiaSource?.let { put("gaia_source", it) }
        opts.isGaiaAvoided?.let { put("isGaiaAvoided", it.toString()) }
    }

    private suspend fun requestPlayUrl(params: MutableMap<String, String>): PlayInfo {
        // Wbi 签名
        val signedUrl = signWbiUrl(BASE_PLAY_URL, params)

        val text = executeGetAsText(signedUrl)

        val root = JSONObject(text)

        val code = root.optInt("code", -1)
        val msg = root.optString("message", "")
        if (code != 0) {
            throw IOException("requestPlayUrl failed: code=$code, message=$msg")
        }

        val data = root.optJSONObject("data") ?: JSONObject()
        val qnSelected = if (data.has("quality")) data.optInt("quality") else null
        val format = if (data.has("format")) data.optString("format") else null
        val timeLengthMs = if (data.has("timelength")) data.optLong("timelength") else null

        val acceptDesc = data.optJSONArray("accept_description").toStringList()
        val acceptQuality = data.optJSONArray("accept_quality").toIntList()

        // MP4
        val durlList = parseDurl(data.optJSONArray("durl"))

        // DASH
        val dash = data.optJSONObject("dash")
        val dashVideo = parseDashArray(dash?.optJSONArray("video"))
        val dashAudio = parseDashArray(dash?.optJSONArray("audio"))

        val dolbyObj = dash?.optJSONObject("dolby")
        val dolby = if (dolbyObj != null) {
            val type = dolbyObj.optInt("type", 0)
            val audios = parseDashArray(dolbyObj.optJSONArray("audio"))
            DolbyAudio(type, audios)
        } else null

        val flacObj = dash?.optJSONObject("flac")
        val flac = if (flacObj != null) {
            val display = flacObj.optBoolean("display", false)
            val audio = flacObj.optJSONObject("audio")?.let { parseDashItem(it) }
            FlacAudio(display, audio)
        } else null

        return PlayInfo(
            code = code,
            message = msg,
            qnSelected = qnSelected,
            format = format,
            timeLengthMs = timeLengthMs,
            acceptDescription = acceptDesc,
            acceptQuality = acceptQuality,
            durl = durlList,
            dashVideo = dashVideo,
            dashAudio = dashAudio,
            dolby = dolby,
            flac = flac,
            raw = root
        )
    }

    private fun parseDurl(arr: JSONArray?): List<Durl> {
        if (arr == null) return emptyList()
        val out = ArrayList<Durl>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val order = o.optInt("order", i + 1)
            val len = o.optLong("length", 0L)
            val size = o.optLong("size", 0L)
            val url = o.optString("url", "")
            val backups = (o.optJSONArray("backup_url") ?: o.optJSONArray("backupUrl")).toStringList()
            out += Durl(order, len, size, url, backups)
        }
        return out
    }

    private fun parseDashArray(arr: JSONArray?): List<DashStream> {
        if (arr == null) return emptyList()
        val out = ArrayList<DashStream>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            parseDashItem(o)?.let(out::add)
        }
        return out
    }

    private fun parseDashItem(o: JSONObject): DashStream? {
        val id = o.optInt("id", -1)
        val baseUrl = o.optString("baseUrl", o.optString("base_url", ""))
        val backups = (o.optJSONArray("backupUrl") ?: o.optJSONArray("backup_url")).toStringList()
        val bandwidth = o.optLong("bandwidth", 0L)
        val mimeType = o.optString("mimeType", o.optString("mime_type", ""))
        val codecs = o.optString("codecs", "")
        val width = o.optInt("width", 0)
        val height = o.optInt("height", 0)
        val frameRate = o.optString("frameRate", o.optString("frame_rate", ""))
        val codecid = o.optInt("codecid", 0)
        if (baseUrl.isEmpty()) return null
        return DashStream(
            id = id,
            baseUrl = baseUrl,
            backupUrls = backups,
            bandwidth = bandwidth,
            mimeType = mimeType,
            codecs = codecs,
            width = width,
            height = height,
            frameRate = frameRate,
            codecid = codecid
        )
    }

    // 请求封装 //

    private suspend fun executeGetAsText(url: HttpUrl): String {
        val cookieHeader = getEffectiveCookies().toCookieHeader()

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", DEFAULT_WEB_UA)
            .header("Referer", REFERER)
            .apply { headerCookieIfPresent(cookieHeader) }
            .get()
            .build()

        return http.newCall(req).executeOrThrow().use { resp ->
            logBiliRejection(url.encodedPath, resp.body.string())
        }
    }

    private suspend fun getJsonWbi(baseUrl: String, params: Map<String, String>): JSONObject {
        val signed = signWbiUrl(baseUrl, params)
        val text = executeGetAsText(signed)
        return JSONObject(text)
    }

    private suspend fun getJson(baseUrl: String, params: Map<String, String>): JSONObject {
        val builder = baseUrl.toHttpUrl().newBuilder()
        params.forEach { (k, v) -> builder.addQueryParameter(k, v) }
        val url = builder.build()
        val text = executeGetAsText(url)
        return JSONObject(text)
    }

    private class BiliBusinessException(val code: Int, message: String) : IOException(message)

    private fun JSONObject.requireSuccessfulData(endpoint: String): JSONObject {
        val code = optInt("code", -1)
        if (code != 0) {
            val message = optString("message").ifBlank { optString("msg") }
            throw BiliBusinessException(code, "Bili $endpoint failed: code=$code, message=$message")
        }
        return optJSONObject("data") ?: JSONObject()
    }

    /**
     * 校验响应 code，并返回数组形态的 `data`。
     *
     * 移动端接口（如 `app.bilibili.com/x/v2/rank/region`）的 `data` 是数组而非对象，
     * 与 [requireSuccessfulData] 区分开。
     */
    private fun JSONObject.requireSuccessfulArray(endpoint: String): JSONArray {
        val code = optInt("code", -1)
        if (code != 0) {
            val message = optString("message").ifBlank { optString("msg") }
            throw IOException("Bili $endpoint failed: code=$code, message=$message")
        }
        return optJSONArray("data") ?: JSONArray()
    }

    // Wbi 签名 //

    private val keyMutex = Mutex()
    @Volatile
    private var cachedMixinKey: String? = null
    @Volatile
    private var cachedAt: Long = 0L

    /**
     * 将原始参数做 Wbi 加签, 返回完整 URL
     */
    private suspend fun signWbiUrl(base: String, paramsIn: Map<String, String>): HttpUrl {
        val mixinKey = getOrRefreshMixinKey()

        // 复制并加入 wts; 对参数值做特殊字符过滤
        val params = paramsIn.mapValues { (_, v) -> filterValue(v) }.toMutableMap()
        val wts = (System.currentTimeMillis() / 1000L).toString()
        params["wts"] = wts

        // key 排序后拼接
        val sorted = params.toSortedMap()
        val query = sorted.entries.joinToString("&") { (k, v) ->
            "${urlEncode(k)}=${urlEncode(v)}"
        }

        val wRid = md5(query + mixinKey)

        val httpUrlBuilder = base.toHttpUrl().newBuilder()
        sorted.forEach { (k, v) -> httpUrlBuilder.addQueryParameter(k, v) }
        httpUrlBuilder.addQueryParameter("w_rid", wRid)
        return httpUrlBuilder.build()
    }

    private fun filterValue(v: String): String {
        return v.replace(Regex("""[!'()*]"""), "")
    }

    private suspend fun getOrRefreshMixinKey(): String {
        val now = System.currentTimeMillis()
        cachedMixinKey?.let { mk ->
            if (now - cachedAt < WBI_CACHE_MS) return mk
        }
        return keyMutex.withLock {
            val againNow = System.currentTimeMillis()
            if (cachedMixinKey != null && againNow - cachedAt < WBI_CACHE_MS) {
                return@withLock cachedMixinKey!!
            }
            val mk = fetchMixinKey()
            cachedMixinKey = mk
            cachedAt = againNow
            mk
        }
    }

    private suspend fun fetchMixinKey(): String {
        return try {
            fetchMixinKeyFromNav()
        } catch (e: Exception) {
            NPLogger.w(TAG, "Fetch Wbi key from nav failed, fallback to ticket", e)
            fetchMixinKeyFromTicket()
        }
    }

    private suspend fun fetchMixinKeyFromNav(): String = withContext(Dispatchers.IO) {
        val cookieHeader = getEffectiveCookies().toCookieHeader()

        val req = Request.Builder()
            .url(NAV_URL)
            .header("User-Agent", DEFAULT_WEB_UA)
            .header("Referer", REFERER)
            .apply { headerCookieIfPresent(cookieHeader) }
            .get()
            .build()

        val text = http.newCall(req).executeOrThrow().use { it.body.string() }
        val jo = JSONObject(text)
        val data = jo.optJSONObject("data") ?: JSONObject()
        val wbiImg = data.optJSONObject("wbi_img") ?: JSONObject()
        val imgUrl = wbiImg.optString("img_url", "")
        val subUrl = wbiImg.optString("sub_url", "")

        ensureValidMixin(imgUrl, subUrl)
    }

    private suspend fun fetchMixinKeyFromTicket(): String = withContext(Dispatchers.IO) {
        val ts = System.currentTimeMillis() / 1000L
        val hexSign = webTicketHmacSha256Hex("ts$ts")
        val urlBuilder = WEB_TICKET_URL.toHttpUrl().newBuilder()
            .addQueryParameter("key_id", "ec02")
            .addQueryParameter("hexsign", hexSign)
            .addQueryParameter("context[ts]", ts.toString())

        val csrf = getEffectiveCookies()["bili_jct"].orEmpty()
        if (csrf.isNotBlank()) {
            urlBuilder.addQueryParameter("csrf", csrf)
        }

        val req = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", WEB_TICKET_UA)
            .post(ByteArray(0).toRequestBody(null))
            .build()

        val text = http.newCall(req).executeOrThrow().use { it.body.string() }
        val jo = JSONObject(text)
        val data = jo.optJSONObject("data") ?: JSONObject()
        val nav = data.optJSONObject("nav") ?: JSONObject()
        val imgUrl = nav.optString("img", "")
        val subUrl = nav.optString("sub", "")

        ensureValidMixin(imgUrl, subUrl)
    }

    private fun ensureValidMixin(imgUrl: String, subUrl: String): String {
        if (imgUrl.isBlank() || subUrl.isBlank()) {
            throw IOException("Invalid wbi mixin url: img=$imgUrl sub=$subUrl")
        }
        val imgKey = imgUrl.substringAfterLast('/').substringBefore('.')
        val subKey = subUrl.substringAfterLast('/').substringBefore('.')
        val raw = imgKey + subKey
        val mixed = StringBuilder()
        for (idx in MIXIN_INDEX) {
            if (idx < raw.length) mixed.append(raw[idx])
        }
        val result = if (mixed.length >= 32) mixed.substring(0, 32) else mixed.toString()
        NPLogger.d(TAG, "Refreshed Wbi mixin key: $result")
        return result
    }

    private fun webTicketHmacSha256Hex(message: String): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        val secretKey = javax.crypto.spec.SecretKeySpec(WEB_TICKET_KEY.toByteArray(), "HmacSHA256")
        mac.init(secretKey)
        return mac.doFinal(message.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private suspend fun getEffectiveCookies(): Map<String, String> = cookieSession.effectiveCookies()

    suspend fun validateLoginSession(): Boolean? = withContext(Dispatchers.IO) {
        val stored = cookieRepo.getCookiesOnce()
        if (stored["SESSDATA"].isNullOrBlank()) {
            return@withContext false
        }
        runCatching { requestNavLoginMid(stored) > 0L }.onFailure { NPLogger.w(TAG, "Login session check failed, state stays unknown", it) }.getOrNull()
    }

    /**
     * 通过 nav 接口查询当前 Cookie 对应的账号 mid
     *
     * 手动导入的 Cookie 可能只有 SESSDATA 没有 DedeUserID, 未登录时返回 null, 请求失败直接抛出
     */
    suspend fun fetchLoginMid(): Long? = withContext(Dispatchers.IO) {
        val stored = cookieRepo.getCookiesOnce()
        if (stored["SESSDATA"].isNullOrBlank()) {
            return@withContext null
        }
        requestNavLoginMid(stored).takeIf { it > 0L }
    }

    private fun requestNavLoginMid(cookies: Map<String, String>): Long {
        val req = Request.Builder()
            .url(NAV_URL)
            .header("User-Agent", DEFAULT_WEB_UA)
            .header("Referer", REFERER)
            .apply { headerCookieIfPresent(cookies.toCookieHeader()) }
            .get()
            .build()
        val text = http.newCall(req).executeOrThrow().use { it.body.string() }
        val jo = JSONObject(text)
        val data = jo.optJSONObject("data") ?: JSONObject()
        val loggedIn = jo.optInt("code", -1) == 0 && data.optBoolean("isLogin", false)
        return (if (loggedIn) data.optLong("mid", 0L) else 0L).also { NPLogger.d(TAG, "Nav login check: code=${jo.optInt("code", -1)}, loggedIn=$loggedIn, hasMid=${it > 0L}") }
    }

    // 工具 / 扩展 //

    /** 只在值非空且非空白时设置 Header (避免递归) */
    private fun Request.Builder.headerCookieIfPresent(value: String?): Request.Builder {
        return if (value.isNullOrBlank()) {
            this
        } else {
            header("Cookie", value)
        }
    }

    private fun Map<String, String>.toCookieHeader(): String? {
        if (isEmpty()) return null
        val header = entries.joinToString("; ") { "${it.key}=${it.value}" }
        return header.ifBlank { null }
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        val out = ArrayList<String>(length())
        for (i in 0 until length()) out += optString(i, "")
        return out
    }

    private fun JSONArray?.toIntList(): List<Int> {
        if (this == null) return emptyList()
        val out = ArrayList<Int>(length())
        for (i in 0 until length()) out += optInt(i)
        return out
    }

    @Throws(IOException::class)
    private fun okhttp3.Call.executeOrThrow(): Response {
        val resp = execute()
        if (!resp.isSuccessful) {
            val code = resp.code
            resp.close()
            throw BiliHttpStatusException(code)
        }
        return resp
    }

    private fun md5(s: String): String {
        val md = MessageDigest.getInstance("MD5")
        val bytes = md.digest(s.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun urlEncode(v: String): String {
        return URLEncoder.encode(v, Charsets.UTF_8.name())
            .replace("+", "%20")
    }

    private fun ensureHttps(url: String?): String {
        if (url.isNullOrBlank()) return ""
        return if (url.startsWith("//")) "https:$url" else url
    }

    /** 封面链接统一为 https（榜单接口可能返回 http 图片） */
    private fun normalizeCoverUrl(url: String?): String {
        val normalized = ensureHttps(url)
        return if (normalized.startsWith("http://")) {
            "https://" + normalized.removePrefix("http://")
        } else {
            normalized
        }
    }

    private fun stripHtml(html: String): String {
        return html.replace(Regex("<.*?>"), "")
    }

    private fun parseDurationToSeconds(s: String?): Int {
        if (s.isNullOrBlank()) return 0
        val parts = s.split(':').mapNotNull { it.toIntOrNull() }
        var total = 0
        for (p in parts) total = total * 60 + p
        return total
    }

    private fun JSONObject.optLongOrNull(name: String): Long? =
        if (has(name)) optLong(name) else null

    private fun PlayInfo.shouldRetryEmptyAudioFetch(): Boolean {
        val hasDashVideo = dashVideo.isNotEmpty()
        val hasMp4Fallback = durl.isNotEmpty()
        return dashAudio.isEmpty() &&
            dolby?.audios.isNullOrEmpty() &&
            flac?.audio == null &&
            (hasDashVideo || hasMp4Fallback)
    }

    private fun buildHtml5FallbackOptions(opts: PlayOptions): PlayOptions {
        return PlayOptions(
            qn = opts.qn,
            fnval = 0,
            fnver = opts.fnver,
            fourk = 0,
            platform = "html5",
            highQuality = 1,
            tryLook = opts.tryLook,
            session = opts.session,
            gaiaSource = opts.gaiaSource,
            isGaiaAvoided = opts.isGaiaAvoided
        )
    }

    private fun bitrateKbpsFromBandwidth(bandwidth: Long): Int =
        max(0, (bandwidth / 1000L).toInt())

    private fun PlayInfo.toProgressiveFallbackStreamInfos(): List<BiliAudioStreamInfo> {
        if (durl.size != 1) return emptyList()
        val item = durl.first()
        val candidateUrls = prioritizeBiliStreamUrls(item.url, item.backupUrls)
        val preferredUrl = candidateUrls.firstOrNull() ?: item.url
        if (preferredUrl.isBlank()) return emptyList()
        return listOf(
            BiliAudioStreamInfo(
                id = null,
                mimeType = "video/mp4",
                bitrateKbps = estimateProgressiveBitrateKbps(item),
                qualityTag = null,
                url = preferredUrl,
                candidateUrls = candidateUrls.ifEmpty { listOf(preferredUrl) }
            )
        )
    }

    private fun estimateProgressiveBitrateKbps(item: Durl): Int {
        if (item.lengthMs <= 0L || item.sizeBytes <= 0L) return 0
        return max(0, ((item.sizeBytes * 8L) / item.lengthMs).toInt())
    }

    // 将 PlayInfo 映射为统一的音频流结构 //

    /**
     * 合并 dash.audio, dash.dolby.audio 和 dash.flac.audio
     * - 普通音轨: qualityTag = null
     * - 杜比音轨: qualityTag = "dolby"
     * - Hi-Res (flac) : qualityTag = "hires"
     *
     * bitrateKbps = bandwidth(Byte/s)*8/1000, 并做非负保护
     */
    fun PlayInfo.toAudioStreamInfos(): List<BiliAudioStreamInfo> {
        val list = mutableListOf<BiliAudioStreamInfo>()

        // 普通音轨
        for (a in dashAudio) {
            val candidateUrls = prioritizeBiliStreamUrls(a.baseUrl, a.backupUrls)
            list += BiliAudioStreamInfo(
                id = a.id,
                mimeType = a.mimeType.ifBlank { "audio/mp4" },
                bitrateKbps = bitrateKbpsFromBandwidth(a.bandwidth),
                qualityTag = null,
                url = candidateUrls.firstOrNull() ?: a.baseUrl,
                candidateUrls = candidateUrls.ifEmpty { listOf(a.baseUrl) }
            )
        }

        // 杜比音轨
        dolby?.audios?.forEach { a ->
            val candidateUrls = prioritizeBiliStreamUrls(a.baseUrl, a.backupUrls)
            list += BiliAudioStreamInfo(
                id = a.id,
                mimeType = a.mimeType.ifBlank { "audio/eac3" },
                bitrateKbps = bitrateKbpsFromBandwidth(a.bandwidth),
                qualityTag = "dolby",
                url = candidateUrls.firstOrNull() ?: a.baseUrl,
                candidateUrls = candidateUrls.ifEmpty { listOf(a.baseUrl) }
            )
        }

        // Hi-Res (flac)
        flac?.audio?.let { a ->
            val candidateUrls = prioritizeBiliStreamUrls(a.baseUrl, a.backupUrls)
            list += BiliAudioStreamInfo(
                id = a.id,
                mimeType = a.mimeType.ifBlank { "audio/flac" },
                bitrateKbps = bitrateKbpsFromBandwidth(a.bandwidth),
                qualityTag = "hires",
                url = candidateUrls.firstOrNull() ?: a.baseUrl,
                candidateUrls = candidateUrls.ifEmpty { listOf(a.baseUrl) }
            )
        }

        return list
    }

    /**
     * 通过 bvid 获取视频分页列表
     */
    suspend fun getVideoPageList(bvid: String): List<VideoPage> = withContext(Dispatchers.IO) {
        val jo = getJson(PAGELIST_URL, mapOf("bvid" to bvid))
        parsePageListResponse(jo)
    }

    /**
     * 通过 aid 获取视频分页列表
     */
    suspend fun getVideoPageList(aid: Long): List<VideoPage> = withContext(Dispatchers.IO) {
        val jo = getJson(PAGELIST_URL, mapOf("aid" to aid.toString()))
        parsePageListResponse(jo)
    }

    /**
     * 版权音乐榜期数列表（一次返回全部年份，调用方自行选取最新期）
     */
    suspend fun getCopyrightMusicRankPeriods(listType: Int): List<BiliMusicRankPeriod> =
        withContext(Dispatchers.IO) {
            val data = getJson(
                baseUrl = MUSIC_RANK_PERIOD_URL,
                params = mapOf("list_type" to listType.toString())
            ).requireSuccessfulData("copyright music periods")
            parseMusicRankPeriods(data)
        }

    /**
     * 指定期数的版权音乐榜单曲目
     */
    suspend fun getCopyrightMusicRankSongs(listId: Long): List<BiliMusicRankSong> =
        withContext(Dispatchers.IO) {
            val data = getJson(
                baseUrl = MUSIC_RANK_SONGS_URL,
                params = mapOf("list_id" to listId.toString())
            ).requireSuccessfulData("copyright music songs")
            parseMusicRankSongs(data)
        }

    /**
     * 音乐分区（rid=3）热门视频榜。
     *
     * 走移动端分区榜接口，`data` 直接是数组（不是 Web 版的 `data.list`），
     * 且每条只给 avid（`param`），bvid 在本地用 [BiliVideoIdCodec] 换算。
     */
    suspend fun getMusicHotRankVideos(): List<BiliMusicHotVideo> = withContext(Dispatchers.IO) {
        val list = getJson(
            baseUrl = MUSIC_HOT_RANK_URL,
            params = mapOf(
                "rid" to MUSIC_ZONE_RID.toString(),
                "type" to "all",
                "pn" to "1",
                "ps" to MUSIC_HOT_RANK_PAGE_SIZE.toString()
            )
        ).requireSuccessfulArray("music hot videos")
        parseMusicHotVideos(list)
    }

    /**
     * 解析分页列表响应
     */
    private fun parsePageListResponse(jo: JSONObject): List<VideoPage> {
        val data = jo.optJSONArray("data") ?: JSONArray()
        val pages = ArrayList<VideoPage>(data.length())

        for (i in 0 until data.length()) {
            val p = data.optJSONObject(i) ?: continue
            val dim = p.optJSONObject("dimension") ?: JSONObject()
            pages += VideoPage(
                cid = p.optLong("cid"),
                page = p.optInt("page"),
                part = p.optString("part"),
                durationSec = p.optInt("duration"),
                width = dim.optInt("width"),
                height = dim.optInt("height")
            )
        }

        return pages
    }

    /**
     * 解析期数响应：data.list 为「年份 -> 期数数组」的对象
     */
    private fun parseMusicRankPeriods(data: JSONObject): List<BiliMusicRankPeriod> {
        val list = data.optJSONObject("list") ?: return emptyList()
        val periods = ArrayList<BiliMusicRankPeriod>()
        list.keys().forEach { year ->
            val arr = list.optJSONArray(year) ?: return@forEach
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optLong("ID", 0L)
                if (id <= 0L) continue
                periods += BiliMusicRankPeriod(
                    id = id,
                    periodNumber = item.optInt("priod", 0),
                    publishTimeSec = item.optLong("publish_time", 0L)
                )
            }
        }
        return periods
    }

    /**
     * 解析版权音乐榜单曲响应
     */
    private fun parseMusicRankSongs(data: JSONObject): List<BiliMusicRankSong> {
        val arr = data.optJSONArray("list") ?: return emptyList()
        val songs = ArrayList<BiliMusicRankSong>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val creationTitle = stripHtml(item.optString("creation_title"))
            val mvCover = normalizeCoverUrl(item.optString("mv_cover"))
            val creationCover = normalizeCoverUrl(item.optString("creation_cover"))
            songs += BiliMusicRankSong(
                musicId = item.optString("music_id"),
                rank = item.optInt("rank", i + 1),
                title = stripHtml(item.optString("music_title")).ifBlank { creationTitle },
                singer = item.optString("singer"),
                album = stripHtml(item.optString("album")),
                coverUrl = mvCover.ifBlank { creationCover },
                videoCoverUrl = creationCover,
                creationAid = item.optLong("creation_aid", 0L),
                creationBvid = item.optString("creation_bvid").trim(),
                creationCid = item.optLong("creation_first_cid", 0L),
                creationDurationSec = item.optInt("creation_duration", 0),
                uploader = stripHtml(item.optString("creation_nickname")),
                uploaderMid = item.optLong("creation_up", 0L),
                heat = item.optLong("heat", 0L),
                canListen = item.optInt("can_listen", 0) == 1,
                // 先保留榜单给出的 MV 身份，上层再按 bvid 补全缺失身份与元信息
                mvAid = item.optLong("mv_aid", 0L),
                mvBvid = item.optString("mv_bvid").trim()
            )
        }
        return songs
    }

    /**
     * 解析音乐分区热门视频响应。
     *
     * 移动端分区榜每条的结构与 Web 版完全不同：
     * - `param` 是 avid 的字符串形式，没有 `bvid` 字段 → 本地用 [BiliVideoIdCodec] 换算
     * - `pub_date` 才是发布时间（Web 版是 `pubdate`）
     * - UP 主信息与统计数据是平铺字段（`name`/`mid`/`play`/`danmaku`），不在 `owner`/`stat` 里
     * - `rname` 等价于 Web 版的 `tname`
     */
    private fun parseMusicHotVideos(arr: JSONArray): List<BiliMusicHotVideo> {
        val videos = ArrayList<BiliMusicHotVideo>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val aid = item.optString("param").trim().toLongOrNull() ?: 0L
            val bvid = BiliVideoIdCodec.aidToBvid(aid)
            if (aid <= 0L || bvid.isBlank()) continue
            videos += BiliMusicHotVideo(
                aid = aid,
                bvid = bvid,
                cid = item.optLong("cid", 0L),
                title = stripHtml(item.optString("title")),
                coverUrl = normalizeCoverUrl(item.optString("cover")),
                durationSec = item.optInt("duration", 0),
                uploader = stripHtml(item.optString("name")),
                uploaderMid = item.optLong("mid", 0L),
                viewCount = item.optLong("play", 0L),
                danmakuCount = item.optLong("danmaku", 0L),
                pubdateSec = item.optLong("pub_date", 0L),
                tname = item.optString("rname")
            )
        }
        return videos
    }

    // CC 字幕 //

    /** 是否带有 B 站登录态，CC 字幕列表只有登录后才下发。 */
    fun hasLoginSession(): Boolean =
        !cookieRepo.getCookiesOnce()["SESSDATA"].isNullOrBlank()

    /**
     * 读取视频分 P 的 CC 字幕轨道。
     *
     * 字幕列表依赖登录态，未登录时官方接口返回空数组。
     */
    suspend fun getPlayerSubtitlePayload(aid: Long, cid: Long): JSONObject {
        require(aid > 0L) { "aid must be positive" }
        require(cid > 0L) { "cid must be positive" }
        return withContext(Dispatchers.IO) {
            val response = getJsonWbi(
                PLAYER_WBI_V2_URL,
                mapOf("aid" to aid.toString(), "cid" to cid.toString())
            )
            response.requireSuccessfulData("player/v2").optJSONObject("subtitle") ?: JSONObject()
        }
    }

    private fun normalizeBiliSubtitleUrl(rawUrl: String?): String {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        return when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://", ignoreCase = true) ->
                "https://${trimmed.substring(7)}"
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            else -> "https://$trimmed"
        }
    }

    /**
     * 下载 CC 字幕文件并返回原始 JSON，调用方可以自行决定解析方式。
     */
    suspend fun getSubtitlePayload(url: String, referer: String? = null): JSONObject {
        val normalized = normalizeBiliSubtitleUrl(url)
        if (normalized.isEmpty()) return JSONObject()
        val httpUrl = normalized.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("invalid subtitle url: $normalized")
        // 字幕地址来自服务端响应，只允许 B 站的 CDN 域名，避免登录 Cookie 被带到第三方主机
        require(isTrustedSubtitleHost(httpUrl.host)) {
            "untrusted subtitle host: ${httpUrl.host}"
        }
        return withContext(Dispatchers.IO) {
            JSONObject(executeSubtitleGetAsText(httpUrl, referer))
        }
    }

    private fun isTrustedSubtitleHost(host: String): Boolean {
        val normalized = host.lowercase()
        return normalized == "hdslb.com" || normalized.endsWith(".hdslb.com") ||
            normalized == "bilibili.com" || normalized.endsWith(".bilibili.com")
    }

    private suspend fun executeSubtitleGetAsText(url: HttpUrl, referer: String?): String {
        val cookieHeader = getEffectiveCookies()
            .toCookieHeader()
            .takeIf { isTrustedSubtitleHost(url.host) }
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", DEFAULT_WEB_UA)
            .header("Referer", referer?.takeIf { it.isNotBlank() } ?: REFERER)
            .header("Origin", "https://www.bilibili.com")
            .apply { headerCookieIfPresent(cookieHeader) }
            .get()
            .build()
        return subtitleHttp.newCall(req).executeOrThrow().use { it.body.string() }
    }

    // 评论 //

    suspend fun getVideoComments(
        aid: Long,
        page: Int = 1,
        pageSize: Int = 20,
        sort: Int = 1
    ): JSONObject = comments.getVideoComments(aid, page, pageSize, sort)

    suspend fun hasCommentLogin(): Boolean =
        comments.hasCommentLogin()

    suspend fun commentCacheSessionKey(): String? =
        comments.commentCacheSessionKey()

    suspend fun getVideoCommentReplies(aid: Long, rootId: String, page: Int, pageSize: Int): JSONObject =
        comments.getVideoCommentReplies(aid, rootId, page, pageSize)

    suspend fun sendVideoComment(
        aid: Long,
        content: String,
        rootId: String? = null,
        parentId: String? = null
    ): JSONObject = comments.sendVideoComment(aid, content, rootId, parentId)

    suspend fun setVideoCommentLiked(aid: Long, commentId: String, liked: Boolean): JSONObject =
        comments.setVideoCommentLiked(aid, commentId, liked)

    // 观看历史 //

    suspend fun hasPlayHistoryLogin(): Boolean = history.hasLogin()

    /** [playedSec] 为 -1 表示已看完 */
    suspend fun reportPlayHeartbeat(target: BiliPlayHistoryTarget, playedSec: Long) =
        history.reportHeartbeat(target, playedSec)

}