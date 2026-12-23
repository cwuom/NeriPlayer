package moe.ouom.neriplayer.platform.library

import java.io.IOException
import java.util.Collections
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.playlistimport.match.ImportTrackCandidate
import moe.ouom.neriplayer.platform.youtube.api.client.FakeYouTubeAuth
import moe.ouom.neriplayer.platform.youtube.api.client.GUEST_AUTH
import moe.ouom.neriplayer.platform.youtube.api.client.LOGIN_AUTH
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicCall
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicClient
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicTestHttp
import moe.ouom.neriplayer.platform.youtube.api.client.bootstrapPage
import moe.ouom.neriplayer.platform.youtube.api.client.browseTab
import moe.ouom.neriplayer.platform.youtube.api.client.json
import moe.ouom.neriplayer.platform.youtube.api.client.libraryPage
import moe.ouom.neriplayer.platform.youtube.api.client.searchPage
import moe.ouom.neriplayer.platform.youtube.api.client.songRow
import okhttp3.Interceptor
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeAccountLibraryTest {
    private val answers = HashMap<String, String>()
    private val auth = FakeYouTubeAuth(LOGIN_AUTH)
    private var onAsk: (YouTubeMusicCall) -> Unit = {}
    private val http = YouTubeMusicTestHttp { call ->
        onAsk(call)
        when {
            call.isBootstrap -> bootstrapPage(loggedIn = true)
            call.payload?.has("continuation") == true -> json(answers.getValue("next"))
            else -> json(answers[call.endpoint] ?: """{"status":"STATUS_SUCCEEDED"}""")
        }
    }
    private val repeatable = Collections.synchronizedMap(HashMap<String, Boolean>())
    private val library = YouTubeAccountLibrary(
        YouTubeMusicClient(auth, http.client.newBuilder().apply {
            interceptors().add(0, Interceptor { chain ->
                repeatable[chain.request().url.encodedPath.removePrefix("/youtubei/v1/")] = chain.retryOnConnectionFailure
                chain.proceed(chain.request())
            })
        }.build()),
        pauseMs = 0L
    )

    private fun song(id: String) = SongItem(1L, "song", "artist", "", 0L, 200_000, null, channelId = "youtubeMusic", audioId = id)

    private fun row(videoId: String, rowId: String) =
        """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$videoId","playlistSetVideoId":"$rowId"}}}"""

    private fun playlist(vararg rows: String) =
        """{"contents":{"twoColumnBrowseResultsRenderer":{"secondaryContents":{"sectionListRenderer":{"contents":[""" +
            """{"musicPlaylistShelfRenderer":{"playlistId":"PLmine","contents":[${rows.joinToString(",")}]}}]}}}}}"""

    private fun nextPage(token: String) =
        """{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"$token"}}}}"""

    private fun sent(endpoint: String): JSONObject = checkNotNull(http.innertubeCalls(endpoint).last().payload)

    private fun actions(): List<Map<String, String>> {
        val list = sent("browse/edit_playlist").getJSONArray("actions")
        return (0 until list.length()).map { index ->
            val action = list.getJSONObject(index)
            action.keys().asSequence().associateWith(action::getString)
        }
    }

    @Test
    fun `the playlists of the account are listed and the liked one is marked`(): Unit = runBlocking {
        answers["browse"] = libraryPage("VLLM" to "Liked", "VLPLmine" to "Mine")
        val (liked, mine) = library.playlists()
        assertEquals(listOf(true, false), listOf(liked.liked, mine.liked))
        assertEquals("PLmine", mine.id)
        assertTrue(liked.id, Regex("LM-[0-9a-f]{12}").matches(liked.id))
    }

    /** “喜欢”的编号要从列表里拿，每个账号的不一样 */
    private suspend fun likedId(): String {
        val page = answers["browse"]
        answers["browse"] = libraryPage("VLLM" to "Liked")
        return library.playlists().single().id.also { if (page != null) answers["browse"] = page }
    }

    @Test
    fun `the liked list of one account is not that of the next`(): Unit = runBlocking {
        val first = likedId()
        assertEquals("the same account keeps it", first, likedId())
        answers["browse"] = playlist(songRow("video-1", "One"))
        assertEquals(1, library.songs(first).size)
        assertEquals("the platform is asked for its own name", "VLLM", sent("browse").getString("browseId"))
        assertRefused("look it up again") { library.songs("LM") }
        auth.auth = LOGIN_AUTH.copy(cookieHeader = "SAPISID=other; SID=other")
        assertTrue(first != likedId())
        http.calls.clear()
        val songs = listOf(song("a"))
        for (use in listOf<suspend () -> Any>({ library.songs(first) }, { library.find(first, songs) }, { library.add(first, songs) }, { library.remove(first, songs) })) {
            assertRefused("look it up again") { use() }
        }
        assertTrue("nothing went out", http.calls.isEmpty())
    }

    @Test
    fun `what was read while the account changed belongs to nobody`(): Unit = runBlocking {
        answers["browse"] = playlist(songRow("video-1", "One"))
        onAsk = { if (it.endpoint == "browse") auth.auth = LOGIN_AUTH.copy(cookieHeader = "SAPISID=other; SID=other") }
        assertRefused("account changed") { library.songs("PLmine") }
    }

    @Test
    fun `an answer without a page is not an empty playlist`(): Unit = runBlocking {
        answers["browse"] = """{"responseContext":{}}"""
        assertRefused("could not be read") { library.add("PLmine", listOf(song("a"))) }
        answers["browse"] = playlist(row("a", "1"), nextPage("more"))
        answers["next"] = """{"responseContext":{}}"""
        assertRefused("could not be read") { library.add("PLmine", listOf(song("a"), song("b"))) }
        assertTrue("nothing is added twice by mistake", http.innertubeCalls("browse/edit_playlist").isEmpty())
    }

    @Test
    fun `playlists of other people are left out`(): Unit = runBlocking {
        fun card(id: String, menu: String) =
            """{"musicTwoRowItemRenderer":{"navigationEndpoint":{"browseEndpoint":{"browseId":"VL$id"}},"title":{"simpleText":"$id"},""" +
                """"menu":{"menuRenderer":{"items":[{"menuNavigationItemRenderer":{"navigationEndpoint":{$menu}}}]}}}}"""
        fun editor(id: String) = """"playlistEditorEndpoint":{"playlistId":"$id"}"""
        val other = """"watchPlaylistEndpoint":{"playlistId":"PLother"}"""
        answers["browse"] = browseTab(
            """{"gridRenderer":{"items":[${card("LM", other)},${card("PLmine", editor("PLmine"))},${card("PLother", other)},${card("PLodd", editor("PLmine"))}]}}"""
        )
        assertEquals(listOf("LM", "PLmine"), library.playlists().map { it.id.substringBefore('-') })
    }

    @Test
    fun `songs and search results are songs of this platform`(): Unit = runBlocking {
        answers["browse"] = playlist(songRow("video-1", "One"))
        assertEquals(listOf("video-1" to "youtubeMusic"), library.songs("PLmine").map { it.audioId to it.channelId })

        answers["search"] = searchPage(songRow("video-2", "晴天", "周杰伦"))
        assertEquals("video-2", library.match(ImportTrackCandidate("晴天", "周杰伦"))?.song?.audioId)
    }

    @Test
    fun `a list that breaks off is not taken for the whole list`(): Unit = runBlocking {
        answers["browse"] = playlist(songRow("video-1", "One"), nextPage("more"))
        answers["next"] = "not json"
        assertRefused("") { library.songs("PLmine") }
    }

    @Test
    fun `songs are named by the account`(): Unit = runBlocking {
        answers["browse"] = playlist(songRow("video-1", "One"), songRow("video-2", "Two"))
        assertEquals(listOf("Two"), library.find("PLmine", listOf(song("video-2"), song("video-9"))).map { it.name })
    }

    @Test
    fun `long changes go out in portions and what was done before a refusal counts`(): Unit = runBlocking {
        answers["browse"] = playlist()
        assertEquals(230, library.add("PLmine", (1..230).map { song("v$it") }))
        assertEquals(listOf(100, 100, 30), http.innertubeCalls("browse/edit_playlist").map { checkNotNull(it.payload).getJSONArray("actions").length() })
        assertEquals("only reading may use a second connection", mapOf("browse" to true, "browse/edit_playlist" to false),
            repeatable.filterKeys { it.startsWith("browse") })
    }

    @Test
    fun `a new playlist is private`(): Unit = runBlocking {
        answers["playlist/create"] = """{"playlistId":"PLnew"}"""
        assertEquals("PLnew", library.create("trip"))
        assertEquals("trip", sent("playlist/create").getString("title"))
        assertEquals("PRIVATE", sent("playlist/create").getString("privacyStatus"))
        answers["playlist/create"] = "{}"
        assertRefused("which playlist") { library.create("trip") }
    }

    @Test
    fun `songs that are already in the playlist are not added again`(): Unit = runBlocking {
        answers["browse"] = playlist(row("a", "1"), nextPage("more"))
        answers["next"] =
            """{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[${row("b", "2")}]}}]}"""

        assertEquals(1, library.add("PLmine", listOf(song("a"), song("b"), song("c"), song("c"))))
        assertEquals("PLmine", sent("browse/edit_playlist").getString("playlistId"))
        assertEquals(
            listOf(mapOf("action" to "ACTION_ADD_VIDEO", "addedVideoId" to "c", "dedupeOption" to "DEDUPE_OPTION_SKIP")), actions()
        )
    }

    @Test
    fun `a song leaves the playlist as often as it was added`(): Unit = runBlocking {
        answers["browse"] = playlist(row("a", "1"), row("b", "2"), row("a", "3"))

        assertEquals(1, library.remove("PLmine", listOf(song("a"), song("z"))))
        assertEquals(listOf("1", "3"), actions().map { it["setVideoId"] })
        assertEquals("ACTION_REMOVE_VIDEO", actions().first()["action"])
    }

    @Test
    fun `the liked playlist changes through likes`(): Unit = runBlocking {
        answers["browse"] = playlist(row("a", "1"))
        val liked = likedId()

        assertEquals(1, library.add(liked, listOf(song("a"), song("b"))))
        assertEquals("b", sent("like/like").getJSONObject("target").getString("videoId"))
        assertEquals(1, library.remove(liked, listOf(song("a"))))
        assertEquals("a", sent("like/removelike").getJSONObject("target").getString("videoId"))
        assertTrue(http.innertubeCalls("browse/edit_playlist").isEmpty())
        library.setLiked(song("c"), true)
        assertEquals("c", sent("like/like").getJSONObject("target").getString("videoId"))
    }

    @Test
    fun `a refused change is an error and is not repeated`(): Unit = runBlocking {
        answers["browse"] = playlist()
        answers["browse/edit_playlist"] = """{"status":"STATUS_FAILED"}"""
        assertRefused("STATUS_FAILED") { library.add("PLmine", listOf(song("a"))) }
        assertEquals(1, http.innertubeCalls("browse/edit_playlist").size)
    }

    @Test
    fun `an edit does not go on in another account`(): Unit = runBlocking {
        answers["browse"] = playlist(row("a", "1"), row("b", "2"))
        val liked = likedId()
        fun switchOn(endpoint: String) {
            auth.auth = LOGIN_AUTH
            http.calls.clear()
            onAsk = { if (it.endpoint == endpoint) auth.auth = LOGIN_AUTH.copy(cookieHeader = "SAPISID=other; SID=other") }
        }
        switchOn("browse")
        assertRefused("account changed") { library.add("PLmine", listOf(song("c"))) }
        switchOn("browse")
        assertRefused("account changed") { library.remove("PLmine", listOf(song("a"))) }
        assertTrue(http.innertubeCalls("browse/edit_playlist").isEmpty())
        switchOn("browse/edit_playlist")
        assertEquals("what the first account got counts", 100, library.add("PLmine", (1..150).map { song("v$it") }))
        assertEquals(1, http.innertubeCalls("browse/edit_playlist").size)
        switchOn("like/like")
        assertEquals(1, library.add(liked, listOf(song("c"), song("d"))))
        assertEquals(1, http.innertubeCalls("like/like").size)
        switchOn("like/removelike")
        assertEquals(1, library.remove(liked, listOf(song("a"), song("b"))))
        assertEquals("the next edit belongs to the new account", 1, library.add("PLmine", listOf(song("c"))))
    }

    @Test
    fun `a renewed login is still the same account`(): Unit = runBlocking {
        answers["browse"] = playlist()
        onAsk = { auth.auth = LOGIN_AUTH.copy(cookieHeader = "${LOGIN_AUTH.cookieHeader}; __Secure-1PSIDTS=${http.calls.size}") }
        assertEquals(150, library.add("PLmine", (1..150).map { song("v$it") }))
    }

    @Test
    fun `nothing works without an account`(): Unit = runBlocking {
        auth.auth = GUEST_AUTH
        assertFalse(library.signedIn)
        assertRefused("not signed in") { library.playlists() }
        assertRefused("not signed in") { library.add("PLmine", listOf(song("a"))) }
        assertTrue(http.calls.isEmpty())
    }

    private fun assertRefused(reason: String, action: suspend () -> Unit) {
        val error = assertThrows(IOException::class.java) { runBlocking { action() } }
        assertTrue("${error.message}", reason in error.message.orEmpty())
    }
}
