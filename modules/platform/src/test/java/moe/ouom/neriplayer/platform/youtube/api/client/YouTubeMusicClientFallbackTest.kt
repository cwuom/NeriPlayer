package moe.ouom.neriplayer.platform.youtube.api.client

import java.util.Locale
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicSearchFilter
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicSearchResultType
import moe.ouom.neriplayer.platform.youtube.api.protocol.YOUTUBE_PLAYER_WEB_REMIX_CLIENT_VERSION
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class YouTubeMusicClientFallbackTest {
    private val originalLocale = Locale.getDefault()
    private val requests = mutableListOf<Request>()
    private val noResults =
        """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":""" +
            """{"contents":[{"itemSectionRenderer":{"contents":[{"messageRenderer":{}}]}}]}}}}]}}}"""

    @Before
    fun pinLocale() = Locale.setDefault(Locale.US)

    @After
    fun restoreLocale() = Locale.setDefault(originalLocale)

    @Test
    fun `search keeps a WEB_REMIX version when only the YouTube page answers`() = runTest {
        val client = client { request ->
            when {
                request.isPage("music.youtube.com") -> redirect(request, "https://music.youtube.com/")
                request.isPage("www.youtube.com") -> reply(request, webPage())
                else -> reply(request, searchPage(songRow("song-1", "First")))
            }
        }

        assertEquals(listOf("song-1"), client.search("query").map { it.videoId })

        val search = requests.last()
        assertEquals(YOUTUBE_PLAYER_WEB_REMIX_CLIENT_VERSION, search.header("X-YouTube-Client-Version"))
        assertEquals("web-key", search.url.queryParameter("key"))
    }

    @Test
    fun `search works without a page when every page keeps redirecting`() = runTest {
        val client = client { request ->
            if (request.url.encodedPath == "/") {
                redirect(request, request.url.toString())
            } else {
                reply(request, searchPage(songRow("song-1", "First")))
            }
        }

        assertEquals(listOf("song-1"), client.search("query").map { it.videoId })
        assertEquals(listOf("song-1"), client.search("again").map { it.videoId })

        // 每个首页最多 6 次请求, 第二次搜索直接用缓存
        assertEquals(12, requests.count { it.url.encodedPath == "/" })
        val version = requests.last().payload().getJSONObject("context").getJSONObject("client").getString("clientVersion")
        assertEquals(YOUTUBE_PLAYER_WEB_REMIX_CLIENT_VERSION, version)
    }

    @Test
    fun `song search falls back to YouTube videos and pages through them`() = runTest {
        val client = client { request ->
            when {
                request.url.encodedPath == "/" -> reply(request, bootstrapPage().body)
                request.url.host == "music.youtube.com" -> reply(request, noResults)
                request.payload().has("continuation") -> reply(request, webSearchPage("v2", "Second", next = "page-2", appended = true))
                else -> reply(request, webSearchPage("v1", "First", next = "page-2"))
            }
        }

        val first = client.searchPage("晴天", YouTubeMusicSearchFilter.Song)
        val second = client.searchPage("晴天", YouTubeMusicSearchFilter.Song, requireNotNull(first.next))

        val song = first.items.single()
        assertEquals("v1", song.videoId)
        assertEquals("First", song.title)
        assertEquals("Jay Chou", song.artist)
        assertEquals(214_000L, song.durationMs)
        assertEquals("https://i.ytimg.com/large.jpg", song.coverUrl)
        assertEquals(YouTubeMusicSearchResultType.Video, song.type)
        assertEquals(listOf("v2"), second.items.map { it.videoId })
        assertNull(second.next)
        // 已登录的账号同样可能搜不到歌曲: 音乐搜索带着登录态, 顶替用的视频搜索不带
        val musicSearches = requests.filter { it.url.host == "music.youtube.com" && it.url.encodedPath.endsWith("/search") }
        assertTrue(musicSearches.isNotEmpty())
        assertTrue(musicSearches.all { it.header("Cookie").orEmpty().contains("SAPISID=") })
        assertTrue(musicSearches.all { it.header("Authorization").orEmpty().startsWith("SAPISIDHASH") })
        val webRequests = requests.filter { it.url.host == "www.youtube.com" }
        assertEquals("晴天", webRequests.first().payload().getString("query"))
        assertEquals("page-2", webRequests.last().payload().getString("continuation"))
        assertTrue(webRequests.all { it.header("Cookie") == "SOCS=CAI" && it.header("Authorization") == null })
    }

    @Test
    fun `a filter without results is an empty page instead of an error`() = runTest {
        val client = client { request ->
            when {
                request.url.encodedPath == "/" -> reply(request, bootstrapPage().body)
                request.url.host == "music.youtube.com" -> reply(request, noResults)
                else -> reply(request, "down", code = 503)
            }
        }

        assertTrue(client.searchPage("x", YouTubeMusicSearchFilter.Video).items.isEmpty())
        assertTrue(client.searchCreators("x").isEmpty())
        assertFalse(requests.any { it.url.host == "www.youtube.com" })
        assertTrue(client.searchPage("x", YouTubeMusicSearchFilter.Song).items.isEmpty())
        assertTrue(requests.any { it.url.host == "www.youtube.com" })
    }

    @Test
    fun `home and explore pass on why YouTube Music gave nothing`() = runTest {
        val notice = "In your area, YouTube Music is only available to Premium members."
        val client = client { request ->
            if (request.url.encodedPath == "/") reply(request, bootstrapPage().body) else reply(request, noticePage(notice))
        }

        assertEquals(notice, noticeOf { client.getHomeFeedPage() })
        assertEquals(notice, noticeOf { client.getExplorePlaylists() })
        assertFalse(client.hasPersonalizedContent())
    }

    private suspend fun noticeOf(load: suspend () -> Unit): String? = try {
        load()
        null
    } catch (error: YouTubeMusicNoticeException) {
        error.notice.text
    }

    private fun noticePage(notice: String) =
        """{"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":""" +
            """{"contents":[{"itemSectionRenderer":{"contents":[{"messageRenderer":{"text":{"runs":[{"text":"$notice"}]}}}]}}]}}}}]}}}"""

    private fun client(route: (Request) -> Response): YouTubeMusicClient {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            route(chain.request())
        }.build()
        return YouTubeMusicClient(FakeYouTubeAuth(LOGIN_AUTH), http)
    }

    private fun Request.isPage(host: String) = url.host == host && url.encodedPath == "/"

    private fun Request.payload() = JSONObject(Buffer().also { body!!.writeTo(it) }.readUtf8())

    private fun webPage() =
        """{"INNERTUBE_API_KEY":"web-key","INNERTUBE_CLIENT_VERSION":"2.20261216.00.00",""" +
            """"VISITOR_DATA":"web-visitor","LOGGED_IN":false}"""

    private fun webSearchPage(videoId: String, title: String, next: String, appended: Boolean = false): String {
        val sections = """[{"itemSectionRenderer":{"contents":[
            {"videoRenderer":{"videoId":"$videoId","title":{"runs":[{"text":"$title"}]},
              "ownerText":{"runs":[{"text":"Jay Chou - Topic"}]},"lengthText":{"simpleText":"3:34"},
              "thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/small.jpg"},{"url":"https://i.ytimg.com/large.jpg"}]}}},
            {"videoRenderer":{"videoId":"live","title":{"runs":[{"text":"Live"}]}}},
            {"reelShelfRenderer":{}}]}},
            {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"$next"}}}}]"""
        return if (appended) {
            """{"onResponseReceivedCommands":[{"appendContinuationItemsAction":{"continuationItems":$sections}}]}"""
        } else {
            """{"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{"sectionListRenderer":{"contents":$sections}}}}}"""
        }
    }

    private fun redirect(request: Request, location: String) =
        reply(request, "", code = 302).newBuilder().header("Location", location).build()

    private fun reply(request: Request, body: String, code: Int = 200): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("test")
        .body(body.toResponseBody())
        .build()
}
