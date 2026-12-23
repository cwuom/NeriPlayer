package moe.ouom.neriplayer.mod.examples

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.runtime.ModCallException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * native-platform.js 对着本机的假服务器跑一遍，只替换接口的主机名，其余代码一字不改
 *
 * 看的是脚本交出来的原样内容，不经过应用那边的读取，应用怎样存、怎样画改了也不影响这里
 */
class NativePlatformExampleTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()

    /** 路径对应的回答。没有准备的是 404 */
    private val answers = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()

    /** 服务器现在认得的凭证 */
    @Volatile
    private var valid = "first"

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
        // 续期看的是脚本里的时间，两边要一致
        harness.clock.set(System.currentTimeMillis())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return answers[request.url.encodedPath]?.invoke(request) ?: MockResponse(code = 404)
            }
        }
        server.start()
        answer("/session") { if ("right" in checkNotNull(it.body).utf8()) json(session("first")) else MockResponse(code = 401) }
        answer("/session/renew") { json(session(valid)) }
        runBlocking { install() }
    }

    @After
    fun tearDown() {
        server.close()
        if (::harness.isInitialized) harness.close()
    }

    private fun answer(path: String, body: String) = answer(path) { json(body) }
    private fun answer(path: String, answer: (RecordedRequest) -> MockResponse) { answers[path] = answer }
    private fun json(body: String) = MockResponse(body = body)

    /** 凭证不对时是 401 */
    private fun member(body: String): (RecordedRequest) -> MockResponse =
        { if (it.headers["Authorization"] == "Bearer $valid") json(body) else MockResponse(code = 401) }

    private suspend fun install() {
        val host = "localhost:${server.port}"
        val script = File(System.getProperty("neri.mod.docs"), "examples/native-platform.js").readText()
            .replace("https://api.example.com", "http://$host").replace("@permission network api.example.com", "@permission network $host")
        // 正式的模组访问公网，测试里换成本机，所以要多给一项局域网权限
        harness.install(script.replaceFirst(" * @permission source", " * @permission source\n * @permission network.lan"))
    }

    private suspend fun signIn(password: String = "right") = harness.manager.accounts.login(ID, mapOf("user" to "u", "password" to password), emptyList())

    private suspend fun ask(method: String, input: JsonObjectBuilder.() -> Unit = {}): JsonElement =
        harness.manager.call(ID, "source.$method", buildJsonObject(input), ModPermission.Source)

    private suspend fun url(
        id: String, quality: String = "high", reason: String = "play", network: String = "wifi", rejected: String? = null
    ): JsonObject = ask("url") {
        putJsonObject("song") { put("id", id) }
        put("quality", quality)
        put("reason", reason)
        put("network", network)
        put("rejected", rejected?.let { buildJsonObject { put("url", it); put("status", 403) } } ?: JsonNull)
    } as JsonObject

    private suspend fun refusal(id: String, quality: String = "high", network: String = "wifi") = url(id, quality, network = network)["refused"]

    private fun failure(action: suspend () -> Unit): ModCallException = assertThrows(ModCallException::class.java) { runBlocking { action() } }

    private operator fun JsonElement?.get(name: String): JsonElement? = (this as? JsonObject)?.get(name)
    private fun JsonElement?.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
    private val JsonElement?.items: List<JsonElement> get() = (this as? JsonArray ?: this["items"] as? JsonArray).orEmpty()
    private fun JsonElement?.texts(name: String): List<String?> = items.map { it.text(name) }

    @Test
    fun itOffersEverythingAPlatformCanDo() = runBlocking {
        val source = checkNotNull(harness.manager.find(ID)?.contributions?.source)
        assertEquals("", harness.log(ID))
        assertEquals(listOf("compact", "standard", "high", "lossless", "master"), source.qualities)
        assertEquals("only levels with a name of their own are listed", listOf("compact" to null, "master" to "hires"), source.levels.map { it.id to it.like })
        assertEquals(listOf("songs", "albums", "artists", "playlists", "lyrics"), source.kinds.map { it.id })
        assertEquals("songs", source.kinds.last().type)
        assertEquals("sleep" to "睡前", source.tags.last().let { it.id to it.title })
        assertEquals(listOf("www.example.com"), source.linkHosts)
        assertEquals(1, source.icon?.layers?.size)
        for (method in listOf("home", "album", "artist", "like", "liked", "save", "comments", "comment", "link", "open", "radio", "played")) {
            assertTrue(method, source.supports(method))
        }
    }

    @Test
    fun aSignInIsRenewedWithoutAnyoneNoticing() = runBlocking {
        assertEquals("a wrong password is not an expired sign-in", "账号或者密码不对", failure { signIn("wrong") }.message)
        assertEquals("小明", signIn())
        assertEquals("""{"token":"first","renewal":"again"}""", harness.vault.sessions[ID])
        assertFalse("the password is not kept", "right" in harness.vault.sessions.toString())

        answer("/me/albums", member("""{"items":[$ALBUM],"more":false}"""))
        valid = "second"
        assertEquals(listOf<String?>("专辑"), ask("savedAlbums") { put("page", 1) }.texts("title"))
        assertEquals(listOf("/session", "/session", "/me/albums", "/session/renew", "/me/albums"), requests.map { it.url.encodedPath })
        assertEquals("Bearer second", requests.last().headers["Authorization"])

        valid = "third"
        answer("/session/renew") { MockResponse(code = 503) }
        failure { ask("savedAlbums") { put("page", 1) } }
        assertTrue("a server in trouble does not sign anyone out", ID in harness.vault.sessions)
        answer("/session/renew") { MockResponse(code = 401) }
        assertEquals("account-expired", failure { ask("savedAlbums") { put("page", 1) } }.code)
    }

    @Test
    fun theLibraryAlsoBringsTheAccountCardUpToDate() = runBlocking {
        assertTrue("nothing to show before signing in, and no error", ask("playlists").items.isEmpty())
        assertTrue(requests.isEmpty())
        signIn()
        answer("/me", member("""{"user":$USER,"items":[{"id":1,"title":"跑步","count":3,"owner":"小明","mine":true},{"id":2,"title":"别人的","count":9}]}"""))
        val lists = ask("playlists")
        assertEquals("", harness.log(ID))
        assertEquals(listOf<String?>("我创建的", "我收藏的"), lists.texts("group"))
        assertEquals(listOf<String?>("true", "false"), lists.texts("editable"))
    }

    @Test
    fun aClipIsPlayedAndSaysWhy() = runBlocking {
        answer("/songs/1/file", """{"url":"https://media.example.com/1.mp3","level":"standard","seconds":600,"need":"plan","clip":{"from":30,"to":60}}""")
        val stream = url("1")
        assertEquals("""{"startMs":30000,"endMs":60000}""", stream["preview"].toString())
        assertEquals("正在试听，这首歌要开通会员", stream["notice"].text("text"))
        assertEquals("https://www.example.com/plans", stream["notice"]["action"].text("url"))
        assertEquals("600000", stream.text("expiresInMs"))
    }

    @Test
    fun theWholeSongCarriesWhatTheAppCanCheck() = runBlocking {
        answer(
            "/songs/1/file",
            """{"url":"https://media.example.com/1.flac","level":"lossless","levels":["standard","lossless"],"seconds":600,"bytes":1000,"md5":"m","codec":"FLAC","kbps":900,"hz":44100,"bits":16}"""
        )
        val stream = url("1", "master", rejected = "https://old.example.com/1.flac?sign=x")
        assertEquals("what is really played is written down", "lossless", stream.text("quality"))
        assertEquals(listOf("standard", "lossless"), (stream["available"] as JsonArray).map { (it as JsonPrimitive).content })
        assertNull(stream["preview"])
        assertNull(stream["notice"])
        assertEquals("1000" to "FLAC", stream.text("size") to stream.text("codec"))
        val asked = requests.last().url
        assertEquals("master" to "play", asked.queryParameter("level") to asked.queryParameter("reason"))
        assertEquals("only the host goes back, not the signed address", "old.example.com", asked.queryParameter("avoid"))
    }

    @Test
    fun refusalsSayTheReasonAndOfferAWayOut() = runBlocking {
        for ((id, need) in listOf("1" to "plan", "2" to "level", "3" to "buy", "4" to "region", "5" to "login", "6" to "new")) {
            answer("/songs/$id/file", """{"need":"$need"}""")
        }
        val plan = refusal("1")
        assertEquals("member" to "这首歌要开通会员", plan.text("reason") to plan.text("message"))
        assertEquals("了解会员", plan["action"].text("title"))
        assertEquals("a lower level would not help", "false", plan.text("tryLower"))
        assertEquals("true", refusal("2", "master").text("tryLower"))
        assertEquals("purchase", refusal("3").text("reason"))
        assertEquals("region", refusal("4").text("reason"))
        assertEquals("the button for signing in comes from the app", "login" to JsonNull, refusal("5").let { it.text("reason") to it["action"] })
        assertEquals("a word the server learned later still gets a sentence", "unavailable" to "这首歌暂时放不了", refusal("6").let { it.text("reason") to it.text("message") })
    }

    @Test
    fun largeFilesWaitForWifiAndABusyServerIsNotTheEndOfTheSong() = runBlocking {
        answer("/songs/1/file", """{"url":"https://media.example.com/1.flac","level":"lossless","seconds":600,"bytes":90000000}""")
        assertEquals("true", refusal("1", "lossless", "cellular").text("tryLower"))
        assertNull(url("1", "lossless")["refused"])
        assertNull("downloads are what the user asked for", url("1", "lossless", reason = "download", network = "cellular")["refused"])
        harness.manager.setSetting(ID, "saveData", JsonPrimitive(false))
        harness.waitFor("the setting") { runBlocking { url("1", "lossless", network = "cellular")["refused"] == null } }

        answer("/songs/2/file") { MockResponse(code = 503) }
        assertEquals("network", failure { url("2") }.code)
        answer("/songs/3/file") { MockResponse(code = 429) }
        assertEquals("limit", refusal("3").text("reason"))
    }

    @Test
    fun songsCarryLinksBadgesAndTheReasonTheyAreGone() = runBlocking {
        answer("/home", """{"daily":[$SONG,{"id":8,"title":"下架","artists":[],"seconds":1,"need":"gone"},{"id":9,"title":"会员","artists":[],"seconds":1,"need":"plan","master":true}],"mixes":[]}""")
        val home = ask("home")
        assertEquals(listOf<String?>("daily", "mixes"), home.texts("id"))
        val (song, gone, member) = home.items.first().items
        assertEquals("7" to "3", (song["artists"] as JsonArray).first().text("id") to song["album"].text("id"))
        assertEquals("200000", song.text("durationMs"))
        assertEquals("[]" to null, song["badges"].toString() to song["disabled"])
        assertEquals("这首歌已经下架了", gone.text("disabled"))
        assertEquals("""["会员",{"text":"母带","tone":"tertiary"}]""", member["badges"].toString())
    }

    @Test
    fun everyKindIsFoundAndEveryTagTurnsItsPages() = runBlocking {
        answer("/search") { json(if (it.url.queryParameter("kind") == "albums") """{"items":[$ALBUM],"more":true}""" else """{"items":[$SONG],"more":false}""") }
        suspend fun search(kind: String) = ask("search") { put("query", "晴 & 天"); put("page", 2); put("kind", kind) }
        assertEquals("true" to "3", search("albums").let { it.text("hasMore") to it.items.single().text("id") })
        assertEquals("晴 & 天" to "2", requests.last().url.let { it.queryParameter("text") to it.queryParameter("page") })
        assertEquals("a kind of its own shows songs", listOf<String?>("晴"), search("lyrics").texts("title"))
        answer("/suggest", """{"words":["热门"]}""")
        assertEquals("""["热门"]""", ask("suggest") { put("text", "") }.toString())

        answer("/explore", """{"songs":[$SONG],"albums":[$ALBUM],"artists":[$ARTIST]}""")
        assertEquals(listOf<String?>("songs", "albums", "artists"), ask("explore").texts("type"))
        answer("/new/albums", """{"items":[$ALBUM],"more":true}""")
        assertEquals("true", ask("exploreMore") { put("section", "albums"); put("page", 3) }.text("hasMore"))
        answer("/playlists", """{"items":[{"id":1,"title":"睡前"}],"more":true}""")
        assertEquals(listOf<String?>("sleep"), ask("explore") { put("tag", "sleep"); put("page", 4) }.also { assertEquals("true", it.text("hasMore")) }.texts("id"))
        assertEquals("sleep" to "4", requests.last().url.let { it.queryParameter("tag") to it.queryParameter("page") })
    }

    @Test
    fun albumsAndArtistsBringTheirOwnHeader() = runBlocking {
        answer("/albums/a%2Fb", """{"id":"a/b","title":"专辑","artists":[],"about":"介绍","count":1,"items":[$SONG],"more":false}""")
        val album = ask("album") { put("id", "a/b"); put("page", 1) }
        assertEquals("介绍" to 1, album.text("description") to album.items.size)
        answer("/artists/7", """{"id":7,"name":"甲","albums":3,"followers":12,"songs":9,"followed":true}""")
        val artist = ask("artist") { put("id", "7") }
        assertEquals("""["12 位粉丝","9 首歌"]""", artist["facts"].toString())
        assertEquals("""["songs","albums",{"id":"similar","title":"相似歌手","type":"artists"}]""", artist["tabs"].toString())
        answer("/artists/7/similar", """{"items":[$ARTIST],"more":false}""")
        assertEquals(listOf<String?>("乙"), ask("artistItems") { put("id", "7"); put("tab", "similar"); put("page", 1) }.texts("name"))
    }

    @Test
    fun aCommentThatWaitsForReviewSaysSo() = runBlocking {
        signIn()
        answer("/songs/1/comments") { json(if (it.method == "POST") """{"held":true}""" else """{"items":[{"id":5,"user":{"id":2,"name":"乙"},"text":"好听","at":1,"likes":2,"replies":0}],"total":1,"more":false}""") }
        val target: JsonObjectBuilder.() -> Unit = { putJsonObject("target") { put("type", "song"); put("id", "1") } }
        val page = ask("comments") { target(); put("page", 1); put("sort", "hot"); put("parent", null as String?) }
        assertEquals("乙", page.items.single()["author"].text("name"))
        assertNull("no empty parameter for the first level", requests.last().url.queryParameter("parent"))
        ask("comment") { target(); put("text", "我也觉得"); put("replyTo", "5") }
        harness.waitFor("the snackbar") { harness.services.snackbars.isNotEmpty() }
        val snackbar = harness.services.snackbars.single()
        assertTrue(snackbar.text, "审核" in snackbar.text)
        assertEquals("看看规则", snackbar.action)
        assertEquals("", harness.log(ID))
    }

    @Test
    fun likesLinksAndRadioAnswerInTheShapeTheAppExpects() = runBlocking {
        answer("/me/likes/check", """{"liked":[2]}""")
        assertEquals("one answer per song, in the same order", "[false,true]", ask("liked") {
            putJsonArray("songs") { for (id in listOf("1", "2")) add(buildJsonObject { put("id", id) }) }
        }.toString())
        answer("/songs/1", SONG)
        val link = ask("link") { putJsonObject("target") { put("type", "song"); put("id", "1") } }
        assertEquals(JsonPrimitive("https://www.example.com/song/1"), link)
        assertEquals("晴", ask("open") { put("url", "https://www.example.com/song/1?from=share") }["song"].text("title"))
        assertEquals("another page of the website belongs to nobody", JsonNull, ask("open") { put("url", "https://www.example.com/constructor/1") })
        answer("/radio", """{"items":[$SONG]}""")
        ask("radio") { put("song", JsonNull); putJsonArray("recent") { add(buildJsonObject { put("id", "4") }) } }
        assertEquals(Json.parseToJsonElement("""{"song":null,"recent":["4"]}"""), Json.parseToJsonElement(checkNotNull(requests.last().body).utf8()))
    }

    private companion object {
        const val ID = "com.example.native-platform"
        const val SONG = """{"id":1,"title":"晴","artists":[{"id":7,"name":"甲"}],"album":{"id":3,"title":"专辑"},"cover":null,"seconds":200}"""
        const val ALBUM = """{"id":3,"title":"专辑","artists":[{"id":7,"name":"甲"}],"count":10,"date":"2026"}"""
        const val ARTIST = """{"id":8,"name":"乙","albums":2}"""
        const val USER = """{"name":"小明","photo":"https://img.example.com/me.jpg","followers":12,"plan":{"name":"月度会员","until":"2027-01-02T00:00:00Z"}}"""
        fun session(token: String) = """{"token":"$token","renewal":"again","user":$USER}"""
    }
}
