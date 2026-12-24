package moe.ouom.neriplayer.mod.examples

import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModAction
import moe.ouom.neriplayer.data.model.extension.ModFileInfo
import moe.ouom.neriplayer.data.model.extension.ModLevelOption
import moe.ouom.neriplayer.data.model.extension.ModPreview
import moe.ouom.neriplayer.data.model.extension.ModQualityKey
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.data.model.extension.ModRejectedUrl
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.extension.ModSongRefusedException
import moe.ouom.neriplayer.data.model.extension.ModUrlReason
import moe.ouom.neriplayer.data.model.extension.ModUrlRequest
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.plain
import moe.ouom.neriplayer.mod.account.ModQrState
import moe.ouom.neriplayer.mod.audio.FakeLxPlatforms
import moe.ouom.neriplayer.mod.audio.LxPlatform
import moe.ouom.neriplayer.mod.audio.LxSongId
import moe.ouom.neriplayer.mod.audio.ModAudio
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModMedia
import moe.ouom.neriplayer.mod.audio.ModPlaylistEdits
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.source.ModCollections
import moe.ouom.neriplayer.mod.source.ModCommentSort
import moe.ouom.neriplayer.mod.source.ModComments
import moe.ouom.neriplayer.mod.source.ModLinked
import moe.ouom.neriplayer.mod.source.ModLinks
import moe.ouom.neriplayer.mod.source.ModPlays
import moe.ouom.neriplayer.mod.source.ModRadio
import moe.ouom.neriplayer.mod.source.ModSync
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.store.InstalledMod
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 音源示例对着本机的假服务器跑完整流程，只替换主机名，其余代码一字不改 */
class ModSourceExamplesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private lateinit var catalog: ModCatalog
    private lateinit var audio: ModAudio
    private val media = ModMedia()
    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val host get() = "localhost:${server.port}"
    private val song = SongItem(186016, "晴天", "周杰伦", "Netease叶惠美", 18905, 269_000, null)

    /** 没有准备回答的请求得到什么 */
    private var serverCode = 404

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
        val platforms = FakeLxPlatforms().apply { found[LxPlatform.QQMusic] = LxSongId("mid") }
        catalog = ModCatalog(harness.manager, platforms)
        audio = ModAudio(harness.manager, platforms, media, harness.clock::get)
    }

    @After
    fun tearDown() {
        server.close()
        if (::harness.isInitialized) harness.close()
    }

    private fun serve(answer: (RecordedRequest) -> String?) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val body = answer(request) ?: return MockResponse(code = serverCode)
                if (body == UNAUTHORIZED) return MockResponse(code = 401)
                return MockResponse(code = if (request.method == "PROPFIND") 207 else 200, body = body)
            }
        }
        server.start()
    }

    private suspend fun install(name: String, vararg hosts: String): InstalledMod {
        val script = hosts.fold(File(System.getProperty("neri.mod.docs"), "examples/$name").readText()) { text, original ->
            text.replace("https://$original", "http://$host").replace("@permission network $original", "@permission network $host")
        }
        // 正式的模组访问公网，测试里换成本机，所以要多给一项局域网权限
        return harness.install(script.replaceFirst(" * @permission source", " * @permission source\n * @permission network.lan"))
    }

    @Test
    fun platformExampleCoversLoginBrowsingAndPlayback() = runBlocking {
        val track = """{"id":7,"title":"T","artists":[{"id":1,"name":"A"},{"id":2,"name":"B"}],"album":{"id":5,"title":"L"},"duration":12}"""
        serve { request ->
            when (request.url.encodedPath) {
                "/login" -> """{"nickname":"Neri","token":"secret","refreshToken":"again"}"""
                "/logout" -> "{}"
                "/search" -> """{"items":[$track],"hasMore":true}"""
                "/explore" -> """{"sections":[{"id":"a","title":"推荐歌单","type":"playlists","items":[{"id":1,"title":"P","count":3}],"hasMore":true},
                    {"id":"b","title":"新歌","type":"songs","items":[$track]}]}""".trimIndent()
                "/me/playlists" -> """{"items":[{"id":2,"title":"Mine"}]}"""
                "/playlists/2" -> """{"playlist":{"id":2,"title":"Mine","creator":"Neri","plays":5},"items":[$track]}"""
                "/tracks/7/stream" -> """{"url":"http://$host/a.flac","quality":"flac"}"""
                "/tracks/7/lyric" -> """{"lrc":"[00:00.00]L","translation":"[00:00.00]译"}"""
                else -> null
            }
        }
        val mod = install("platform-source.js", "api.example.com")
        assertTrue("nothing is listed before signing in", catalog.playlists(mod.id).isEmpty())
        assertTrue(requests.isEmpty())

        assertEquals("Neri", harness.manager.accounts.login(mod.id, mapOf("user" to "u", "password" to "p"), emptyList()))
        assertEquals("""{"token":"secret","refreshToken":"again"}""", harness.vault.sessions[mod.id])
        assertNull(requests.last().headers["Authorization"])

        val found = catalog.search(mod.id, "周 杰&伦", 1)
        assertTrue(found.hasMore)
        assertEquals("周 杰&伦", requests.last().url.queryParameter("q"))
        assertEquals("Bearer secret", requests.last().headers["Authorization"])
        val first = found.songs.single()
        assertEquals("A / B", first.artist)
        assertEquals(12_000L, first.durationMs)
        assertEquals(listOf("推荐歌单", "新歌"), catalog.explore(mod.id).sections.map { it.title })
        catalog.playlistSongs(catalog.playlists(mod.id).single(), 1).let {
            assertEquals("T", it.songs.single().name)
            assertEquals("Neri" to 5L, it.playlist?.let { list -> list.creator to list.playCount })
        }

        val stream = audio.resolve(first, "jymaster")
        assertEquals("lossless", stream.quality)
        assertEquals("flac_hi", requests.last().url.queryParameter("quality"))
        assertEquals("[00:00.00]译", audio.lyrics(first)?.translated)

        harness.manager.setSetting(mod.id, "region", JsonPrimitive("global"))
        catalog.search(mod.id, "q", 1)
        assertEquals("global", requests.last().url.queryParameter("region"))
        harness.manager.accounts.logout(mod.id)
        assertEquals("/logout", requests.last().url.encodedPath)
        assertTrue(harness.vault.sessions.isEmpty())
    }

    /** 分类搜索、歌手页、专辑页、探索页的分类和首页的分区，都从用户点得到的地方走一遍 */
    @Test
    fun platformExampleOpensArtistsAlbumsTagsAndHome() = runBlocking {
        val track = """{"id":7,"title":"T","artists":[{"id":1,"name":"A"}],"album":{"id":5,"title":"L"},"duration":12,"trial":true}"""
        val album = """{"id":5,"title":"L","artist":"A","description":"About","count":9,"released":"2026-12-01"}"""
        val artist = """{"id":1,"name":"A","genre":"民谣","bio":"Bio","fans":12,"songs":34}"""
        serve { request ->
            when (request.url.encodedPath) {
                "/login" -> ACCOUNT
                "/search" -> """{"items":[${when (request.url.queryParameter("type")) { "albums" -> album; "artists" -> artist; else -> track }}]}"""
                "/suggest" -> """{"words":["晴天","雨天"]}"""
                "/explore" -> """{"sections":[{"id":"new","title":"新专辑","type":"albums","items":[$album],"hasMore":true}],"hasMore":true}"""
                "/sections/new" -> """{"type":"albums","items":[$album,{"id":6,"title":"M"}]}"""
                "/artists/1" -> artist
                "/artists/1/live" -> """{"items":[{"id":8,"title":"Gone","artists":[],"duration":1,"removed":true}]}"""
                "/albums/5" -> """{"album":$album,"items":[$track]}"""
                "/me/daily" -> """{"sections":[{"id":"daily","title":"每日推荐","type":"songs","items":[$track]}]}"""
                else -> null
            }
        }
        val mod = install("platform-source.js", "api.example.com")
        val source = checkNotNull(mod.contributions.source)
        assertEquals(listOf("songs", "albums", "artists", "playlists"), source.kinds.map { it.id })
        assertEquals(listOf("流行", "民谣", "古典"), source.tags.map { it.title })
        assertTrue("the tab has its own icon", source.icon != null)
        assertEquals(listOf("晴天", "雨天"), catalog.suggest(mod.id, ""))

        val found = catalog.search(mod.id, "q", 1).songs.single()
        assertEquals(listOf("试听"), found.modInfo?.badges?.map { it.text })
        assertEquals("1" to "5", found.modInfo?.let { it.artists.single().id to it.albumId })

        val singer = catalog.search(mod.id, "q", 1, source.kinds[2]).items.artists.single()
        assertEquals("民谣", singer.detail)
        val page = catalog.artist(singer)
        assertEquals(listOf("12 位粉丝", "34 首歌"), page.facts)
        assertEquals("这首歌已经下架", catalog.artistItems(singer, page.tabs.last(), 1).songs.single().modInfo?.disabled)

        val opened = catalog.albumSongs(catalog.search(mod.id, "q", 1, source.kinds[1]).items.albums.single(), 1)
        assertEquals("About" to "2026-12-01", opened.album?.let { it.description to it.date })
        assertEquals("T", opened.songs.single().name)

        val explored = catalog.explore(mod.id, tag = "folk", page = 2)
        assertEquals("folk" to "2", requests.last().url.let { it.queryParameter("tag") to it.queryParameter("page") })
        val section = explored.sections.single()
        assertTrue(explored.hasMore && section.more)
        assertEquals(listOf("5", "6"), catalog.exploreMore(mod.id, section.id, section.type, 1).items.albums.map { it.id })

        val before = requests.size
        harness.manager.home.open()
        harness.manager.home.refresh(force = true)
        assertEquals("nothing is asked before signing in", before, requests.size)
        harness.manager.accounts.login(mod.id, mapOf("user" to "u", "password" to "p"), emptyList())
        harness.manager.home.refresh(force = true)
        assertEquals(listOf("daily"), harness.manager.home.sections.value[mod.id]?.of(checkNotNull(harness.manager.find(mod.id)))?.map { it.id })
    }

    @Test
    fun platformExampleHasItsOwnQualitiesAndAsksForAnotherServer() = runBlocking {
        serve { """{"url":"http://$host/a.flac","quality":"flac_master","qualities":["mp3_128","new_one","flac_master"],"expiresIn":600,"file":"f7","size":9}""" }
        val mod = install("platform-source.js", "api.example.com")
        val song = song.copy(mediaUri = ModSongRef(mod.id, "7").mediaUri)
        val master = ModQualityKey.of("master")
        assertEquals("hires", audio.qualityFor(song, "hires", ModQualityUse.Stream))
        audio.chooseQuality(song, master, ModQualityUse.Stream)
        assertEquals(master, audio.qualityFor(song, "hires", ModQualityUse.Stream))

        val stream = audio.resolve(song, master)
        assertEquals("flac_master", requests.last().url.queryParameter("quality"))
        assertNull(requests.last().url.queryParameter("avoid"))
        assertEquals(master, stream.quality)
        assertEquals(listOf("standard", master), stream.choices.map(ModLevelOption::key))
        assertTrue(stream.choices.last().let { it.title in setOf("母带", "Master") && it.detail == "192 kHz / 24 bit" })
        assertEquals(ModFileInfo("f7", 9, null, 600_000), stream.file)
        assertNull(stream.preview)

        audio.resolve(song, master, ModUrlRequest(ModUrlReason.Refresh, ModRejectedUrl(stream.url, 403)))
        assertEquals("localhost", requests.last().url.queryParameter("avoid"))
    }

    @Test
    fun platformExampleTellsClipsFromSongsItRefuses() = runBlocking {
        var answer = ""
        serve { answer }
        val mod = install("platform-source.js", "api.example.com")
        val song = song.copy(mediaUri = ModSongRef(mod.id, "7").mediaUri)
        val member = ModAction(mod.id, "看看会员", url = "https://www.example.com/member")

        answer = """{"url":"http://$host/clip.mp3","quality":"mp3_320","clip":{"start":30,"end":90}}"""
        val clip = audio.resolve(song, "exhigh")
        assertEquals(ModPreview(30_000, 90_000), clip.preview)
        assertEquals("正在试听，开通会员听完整版" to member, clip.notice to clip.action)

        fun refusal() = assertThrows(ModSongRefusedException::class.java) { runBlocking { audio.resolve(song, "lossless") } }
        answer = """{"reason":"login"}"""
        assertEquals(ModAction(mod.id, "去登录", login = true), refusal().action)

        answer = """{"reason":"member"}"""
        requests.clear()
        assertEquals("开通会员才能听" to member, refusal().let { it.userMessage to it.action })
        assertEquals("lower levels were worth a try", listOf("flac", "mp3_320", "mp3_128"), requests.map { it.url.queryParameter("quality") })

        answer = """{"reason":"closed","message":"停服维护"}"""
        assertEquals("停服维护", refusal().userMessage)
    }

    @Test
    fun platformExampleRenewsTheSignInByItself() = runBlocking {
        harness.clock.set(System.currentTimeMillis())
        var valid = "first"
        var refreshable = true
        serve { request ->
            val token = request.headers["Authorization"]?.removePrefix("Bearer ")
            when (request.url.encodedPath) {
                "/login" -> """{"nickname":"Neri","token":"first","refreshToken":"again"}"""
                "/login/refresh" -> if (refreshable) """{"token":"$valid","refreshToken":"again"}""" else null
                "/search" -> if (token == valid) """{"items":[]}""" else UNAUTHORIZED
                else -> null
            }
        }
        val mod = install("platform-source.js", "api.example.com")
        suspend fun search() = catalog.search(mod.id, "q", 1).songs.size
        fun failure() = assertThrows(IOException::class.java) { runBlocking { search() } }.message.orEmpty()
        assertTrue("there is nothing to renew yet", "请先登录" in failure())
        harness.manager.accounts.login(mod.id, mapOf("user" to "u", "password" to "p"), emptyList())
        assertEquals(0, search())

        valid = "second"
        assertEquals("the search simply works", 0, search())
        assertEquals("""{"refreshToken":"again"}""", requests.first { it.url.encodedPath == "/login/refresh" }.body?.utf8())
        assertTrue("second" in harness.vault.sessions.getValue(mod.id))

        valid = "third"
        refreshable = false
        assertTrue("404" in failure())
        assertEquals("a server that is down does not sign the user out", false, harness.manager.find(mod.id)?.accountExpired)
        serverCode = 401
        failure()
        assertEquals(true, harness.manager.find(mod.id)?.accountExpired)
    }

    @Test
    fun platformExampleSignsInByPageOrCodeAndEditsPlaylists() = runBlocking {
        val states = ArrayDeque(listOf("""{"state":"waiting"}""", """{"state":"scanned"}""", ACCOUNT))
        val track = """{"id":7,"title":"晴天","artists":[{"name":"周杰伦"}],"duration":269}"""
        serve { request ->
            when (request.url.encodedPath) {
                "/login/web" -> ACCOUNT
                "/login/qr" -> """{"key":"k 1","url":"https://www.example.com/scan"}"""
                "/login/qr/k%201" -> states.removeFirst()
                "/me/playlists" -> if (request.method == "POST") """{"id":9}""" else """{"items":[{"id":2,"title":"Mine"},{"id":3,"title":"Theirs","mine":false}]}"""
                "/playlists/9/add", "/playlists/2/remove" -> "{}"
                "/search" -> """{"items":[$track]}"""
                else -> null
            }
        }
        val mod = install("platform-source.js", "api.example.com")
        val accounts = harness.manager.accounts
        val login = mod.contributions.source?.login
        assertEquals(listOf("sid"), login?.web?.done)
        assertTrue("the page belongs to a host the mod asked for", mod.allowedHosts().any { it.matches("www.example.com", 443) })
        assertEquals("Neri", accounts.finishWeb(mod.id, mapOf("sid" to "s"), "https://www.example.com/home", "agent"))
        assertEquals("""{"sid":"s"}""", requests.last().body?.utf8())
        accounts.logout(mod.id)

        val code = accounts.startQr(mod.id)
        assertEquals("https://www.example.com/scan" to "用示例平台的手机应用扫码", code.text to code.hint)
        assertEquals(listOf(ModQrState.Waiting, ModQrState.Scanned, ModQrState.Done), List(3) { accounts.checkQr(mod.id, code) })
        assertEquals("Neri", harness.manager.find(mod.id)?.accountName)

        val edits = ModPlaylistEdits(harness.manager, catalog)
        assertEquals(listOf(true, false), catalog.playlists(mod.id).map { it.editable })
        val fresh = edits.create(mod.id, "跑步")
        assertEquals("""{"title":"跑步"}""", requests.last().body?.utf8())
        assertEquals("a song from elsewhere is looked up first", 1, edits.add(fresh, listOf(song)).added)
        assertEquals("/playlists/9/add" to """{"tracks":["7"]}""", requests.last().let { it.url.encodedPath to it.body?.utf8() })
        edits.remove(catalog.playlists(mod.id).first(), catalog.search(mod.id, "晴天", 1).songs)
        assertEquals("/playlists/2/remove" to """{"tracks":["7"]}""", requests.last().let { it.url.encodedPath to it.body?.utf8() })
    }

    @Test
    fun platformExampleKeepsTheAccountInStepWithTheApp() = runBlocking {
        val track = """{"id":7,"title":"T","artists":[{"name":"A"}],"duration":12}"""
        val album = """{"id":5,"title":"L","artists":[{"name":"A"}],"count":9}"""
        serve { request ->
            when (request.url.encodedPath) {
                "/login" -> """{"nickname":"Neri","token":"t","refreshToken":"r","avatar":"https://cdn.example.com/me.jpg","followers":3,"plan":{"name":"Plus","until":4102444800000}}"""
                "/me/likes/check" -> """{"ids":[7]}"""
                "/me/albums" -> """{"items":[$album],"hasMore":true}"""
                "/me/artists" -> """{"items":[{"id":8,"name":"A","intro":"I"}]}"""
                "/tracks/7/comments" -> """{"items":[{"id":1,"user":{"name":"B"},"text":"<b>hi</b>","time":1700000000,"likes":2,"liked":true}],"total":1}"""
                "/find/song" -> track
                "/find/album" -> album
                "/radio", "/search" -> """{"items":[$track]}"""
                "/me/playlists" -> """{"items":[{"id":2,"title":"Mine","folder":"Gym"}]}"""
                else -> if (request.method == "POST") "{}" else null
            }
        }
        val mod = install("platform-source.js", "api.example.com")
        val manager = harness.manager
        manager.accounts.login(mod.id, mapOf("user" to "u", "password" to "p"), emptyList())
        val card = manager.find(mod.id)!!.accountCard
        assertEquals(listOf("https://cdn.example.com/me.jpg", "3 位粉丝", "Plus"), listOf(plain(card.avatarUrl), card.detail, card.badge))
        fun sent() = requests.last().let { it.url.encodedPath to it.body?.utf8() }

        val collections = ModCollections(manager)
        val saved = collections.albums(mod.id, 1)
        assertEquals(listOf("L", "A", 9), saved.items.single().let { listOf(it.title, it.subtitle, it.songCount) })
        assertTrue(saved.hasMore)
        assertEquals("I", collections.artists(mod.id, 1).items.single().subtitle)
        collections.save(saved.items.single(), saved = true)
        assertEquals("/me/saved" to """{"type":"album","id":"5","saved":true}""", sent())

        val mine = catalog.playlists(mod.id).single()
        assertEquals("Gym", mine.group)
        val edits = ModPlaylistEdits(manager, catalog)
        edits.rename(mine, "New", "About")
        assertEquals("/playlists/2/edit" to """{"title":"New","description":"About"}""", sent())
        edits.delete(mine)
        assertEquals("/playlists/2/delete", requests.last().url.encodedPath)

        val links = ModLinks(manager)
        val opened = (links.open("https://www.example.com/song/7?from=x") as ModLinked.Track).song
        assertEquals("L", (links.open("https://www.example.com/album/5") as ModLinked.Collection).target.title)
        val count = requests.size
        assertNull("another site is none of its business", links.open("https://other.example.com/song/7"))
        assertEquals(count, requests.size)
        val target = ModTarget.of(opened)!!
        assertEquals("https://www.example.com/song/7", links.link(target))

        val comments = ModComments(manager)
        val first = comments.load(target, 1, ModCommentSort.Newest).comments.single()
        assertEquals(listOf("B", "<b>hi</b>", 1_700_000_000_000L, true), listOf(first.author, first.text, first.time, first.liked))
        assertEquals("new", requests.last().url.queryParameter("sort"))
        comments.send(target, "yes", first.id)
        assertEquals("/tracks/7/comments/add" to """{"text":"yes","replyTo":"1"}""", sent())
        comments.like(target, first.id, liked = false)
        assertEquals("/comments/1/like" to """{"liked":false}""", sent())

        assertEquals("T", ModRadio(manager).next(mod.id, null, listOf(opened)).single().name)
        assertEquals("/radio" to """{"seed":null,"played":["7"]}""", sent())
        val plays = ModPlays(manager)
        plays.report(opened, playedMs = 61_000, completed = false)
        assertEquals("nothing is reported before the user turns it on", "/radio", requests.last().url.encodedPath)
        manager.setSynced(mod.id, ModSync.Plays, on = true)
        plays.report(opened, playedMs = 61_000, completed = false)
        assertEquals("/me/history" to """{"track":"7","seconds":61,"completed":false}""", sent())
    }

    @Test
    fun archiveExampleGroupsFormatsAndEscapesPaths() = runBlocking {
        serve { request ->
            when (request.url.encodedPath) {
                "/advancedsearch.php" -> """{"response":{"numFound":31,"start":0,"docs":[{"identifier":"item-1","title":["First","x"],"creator":"C"}]}}"""
                "/metadata/item-1" -> """
                    {"metadata":{"title":"Album","creator":"C"},"files":[
                      {"name":"d1/01 Song #1.flac","title":"Song 1","length":"61.5"},
                      {"name":"d1/01 Song #1.mp3","length":"01:02"},
                      {"name":"d1/02.ogg"},{"name":"cover.jpg"}]}
                """.trimIndent()
                "/metadata/gone" -> "{}"
                else -> null
            }
        }
        val mod = install("internet-archive.js", "archive.org")
        val album = catalog.explore(mod.id).sections.first().playlists.single()
        assertEquals("First", album.title)
        val songs = catalog.playlistSongs(album, 1).songs
        assertEquals(listOf("Song 1", "02"), songs.map { it.name })
        assertEquals(listOf(61_500L, 0L), songs.map { it.durationMs })
        val requested = requests.size
        assertEquals("http://$host/download/item-1/d1/01%20Song%20%231.mp3", plain(audio.resolve(songs.first(), "standard").url))
        audio.resolve(songs.first(), "lossless").let {
            assertEquals("http://$host/download/item-1/d1/01%20Song%20%231.flac", plain(it.url))
            assertEquals("audio/flac", it.mimeType)
        }
        assertEquals("the item is fetched once", requested, requests.size)

        val page = catalog.search(mod.id, "a:b) OR (c", 1)
        assertTrue(page.hasMore)
        assertEquals("collection:netlabels AND (a b OR c) AND mediatype:audio", requests.last().url.queryParameter("q")?.replace(Regex(" +"), " "))
        assertEquals(true, plain(audio.resolve(page.songs.single(), "exhigh").url)?.endsWith(".mp3"))
    }

    @Test
    fun webdavExampleReachesOnlyTheServerTheUserEntered() = runBlocking {
        fun entry(path: String, folder: Boolean) =
            "<D:response><D:href>$path</D:href><D:propstat><D:prop><D:resourcetype>${if (folder) "<D:collection/>" else ""}</D:resourcetype></D:prop></D:propstat></D:response>"
        serve { request ->
            if (request.headers["Authorization"] != "Basic dTpw") return@serve null
            val entries = when (request.url.encodedPath) {
                "/music", "/music/" -> entry("/music/", true) + entry("/music/Jay/", true) + entry("/music/readme.txt", false)
                "/music/Jay/" -> entry("/music/Jay/", true) + entry("http://$host/music/Jay/01%20%E5%91%A8%E6%9D%B0%E4%BC%A6%20-%20%E6%99%B4%E5%A4%A9.mp3", false)
                else -> return@serve null
            }
            """<?xml version="1.0"?><D:multistatus xmlns:D="DAV:">$entries</D:multistatus>"""
        }
        val mod = harness.install(File(System.getProperty("neri.mod.docs"), "examples/webdav.js").readText())
        assertTrue(mod.manifest.networkHosts.isEmpty())
        val form = mapOf("server" to "http://$host/music", "user" to "u", "password" to "p")
        assertThrows(IOException::class.java) { runBlocking { harness.manager.accounts.login(mod.id, form, emptyList()) } }
        assertTrue("the host is unreachable until the user enters it", requests.isEmpty())
        assertThrows(IOException::class.java) {
            runBlocking { harness.manager.accounts.login(mod.id, form + ("password" to "wrong"), listOf(host)) }
        }
        assertEquals("u", harness.manager.accounts.login(mod.id, form, listOf(host)))

        val playlist = catalog.playlists(mod.id).single()
        assertEquals("Jay", playlist.title)
        assertEquals(1, playlist.songCount)
        val own = catalog.playlistSongs(playlist, 1).songs.single()
        assertEquals("周杰伦" to "晴天", own.artist to own.name)
        assertEquals("晴天", catalog.search(mod.id, "周 晴", 1).songs.firstOrNull()?.name ?: catalog.search(mod.id, "晴天", 1).songs.single().name)
        val stream = audio.resolve(own, "exhigh")
        OkHttpClient.Builder().addInterceptor(media).addNetworkInterceptor(media.connections).build()
            .newCall(Request.Builder().url(stream.url).build()).execute().close()
        assertEquals("Basic dTpw", requests.last().headers["Authorization"])

        assertNull("filling in is off by default", audio.replace(song, "exhigh", unavailable = true))
        harness.manager.setSetting(mod.id, "fillIn", JsonPrimitive(true))
        assertNull("songs that still play are left alone", audio.replace(song, "exhigh", unavailable = false))
        assertEquals(stream.url, audio.replace(song, "exhigh", unavailable = true)?.url)
        harness.manager.setGranted(mod.id, ModPermission.PlaybackModify, false)
        assertNull(audio.replace(song, "exhigh", unavailable = true))

        harness.manager.accounts.logout(mod.id)
        assertTrue(harness.manager.find(mod.id)?.allowedHosts().orEmpty().isEmpty())
        assertThrows(IOException::class.java) { runBlocking { audio.resolve(own, "exhigh") } }
        Unit
    }

    @Test
    fun lxExamplePlaysThroughTheCompatibilityLayer() = runBlocking {
        serve { request -> if (request.url.encodedPath == "/wy/url") """{"url":"https://cdn.example.com/a.mp3"}""" else null }
        val text = File(System.getProperty("neri.mod.docs"), "examples/lx-source.js").readText()
        // 洛雪脚本不能申请局域网，测试经由可以解析到本机的域名也会被拒绝，这里确认确实如此
        val mod = harness.install(text.replace("https://api.example.com", "http://$host"))
        assertEquals(setOf("wy", "tx"), mod.contributions.lxSources.keys)
        assertNull(audio.replace(song, "standard", unavailable = true))
        assertTrue(harness.log(mod.id), "local network" in harness.log(mod.id))
        assertTrue(requests.isEmpty())
    }

    private companion object {
        const val UNAUTHORIZED = "unauthorized"
        const val ACCOUNT = """{"state":"done","nickname":"Neri","token":"t","refreshToken":"r"}"""
    }
}
