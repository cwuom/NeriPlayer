package moe.ouom.neriplayer.platform.youtube.api.client

import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicRequestLocale
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicSearchCursor
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicSearchPage
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicSearchResult
import moe.ouom.neriplayer.platform.youtube.api.parser.YouTubeWebSearchParser
import moe.ouom.neriplayer.platform.youtube.api.protocol.YOUTUBE_WEB_SEARCH_CLIENT_VERSION
import moe.ouom.neriplayer.platform.youtube.api.protocol.YouTubeMusicLocaleResolver
import moe.ouom.neriplayer.platform.youtube.api.transport.YOUTUBE_DEFAULT_WEB_USER_AGENT
import moe.ouom.neriplayer.platform.youtube.api.transport.YOUTUBE_WEB_ORIGIN
import moe.ouom.neriplayer.platform.youtube.api.transport.appendYouTubeConsentCookie
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

private const val WEB_SEARCH_VIDEOS_PARAMS = "EgIQAQ%3D%3D"
private const val WEB_SEARCH_MAX_PAGES = 20

/**
 * 普通 YouTube 的视频搜索
 *
 * 在韩国等地区, YouTube Music 对未登录和部分已登录的会话都不返回歌曲, 而同一首歌的官方视频在
 * www.youtube.com 上仍然搜得到, 也能用同一个 videoId 播放; 请求按游客发出, 不带账号 Cookie
 */
internal class YouTubeWebVideoSearch(private val executeJson: (Request) -> JSONObject) {
    fun firstPage(query: String): YouTubeMusicSearchPage<YouTubeMusicSearchResult> {
        val payload = JSONObject().put("query", query).put("params", WEB_SEARCH_VIDEOS_PARAMS)
        // 个别国家代码 (如 CN) 会得到空列表, 与 YouTube Music 一样换到备用地区再试
        val pages = YouTubeMusicLocaleResolver.requestCandidates().asSequence()
            .map { locale -> fetch(payload, locale, emptySet()) }
        return pages.firstOrNull { it.items.isNotEmpty() } ?: YouTubeMusicSearchPage(emptyList())
    }

    fun nextPage(cursor: YouTubeMusicSearchCursor): YouTubeMusicSearchPage<YouTubeMusicSearchResult> =
        fetch(JSONObject().put("continuation", cursor.token), cursor.locale, cursor.visitedTokens)

    private fun fetch(
        payload: JSONObject,
        locale: YouTubeMusicRequestLocale,
        visited: Set<String>
    ): YouTubeMusicSearchPage<YouTubeMusicSearchResult> {
        val root = executeJson(request(payload, locale))
        val next = YouTubeWebSearchParser.continuation(root)
            ?.takeIf { it !in visited && visited.size < WEB_SEARCH_MAX_PAGES - 1 }
            ?.let { YouTubeMusicSearchCursor(it, locale, visited + it, fromYouTubeWeb = true) }
        return YouTubeMusicSearchPage(YouTubeWebSearchParser.parseVideos(root), next)
    }

    private fun request(payload: JSONObject, locale: YouTubeMusicRequestLocale): Request {
        val client = JSONObject()
            .put("clientName", "WEB")
            .put("clientVersion", YOUTUBE_WEB_SEARCH_CLIENT_VERSION)
            .put("hl", locale.hl)
            .put("gl", locale.gl)
        val body = JSONObject(payload.toString()).put("context", JSONObject().put("client", client))
        return Request.Builder()
            .url("$YOUTUBE_WEB_ORIGIN/youtubei/v1/search?prettyPrint=false")
            .header("User-Agent", YOUTUBE_DEFAULT_WEB_USER_AGENT)
            .header("Accept-Language", locale.acceptLanguage)
            .header("Cookie", appendYouTubeConsentCookie(""))
            .header("Origin", YOUTUBE_WEB_ORIGIN)
            .header("Referer", "$YOUTUBE_WEB_ORIGIN/")
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", YOUTUBE_WEB_SEARCH_CLIENT_VERSION)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
    }
}
