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
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.plain
import moe.ouom.neriplayer.mod.audio.LxPlatform
import moe.ouom.neriplayer.mod.audio.LxSongId
import moe.ouom.neriplayer.mod.audio.FakeLxPlatforms
import moe.ouom.neriplayer.mod.audio.ModAudio
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModMedia
import moe.ouom.neriplayer.mod.manifest.ModPermission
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
                val body = answer(request) ?: return MockResponse(code = 404)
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
        val track = """{"id":7,"title":"T","artists":[{"name":"A"},{"name":"B"}],"album":{"title":"L"},"duration":12}"""
        serve { request ->
            when (request.url.encodedPath) {
                "/login" -> """{"nickname":"Neri","token":"secret"}"""
                "/logout" -> "{}"
                "/search" -> """{"items":[$track],"hasMore":true}"""
                "/recommend" -> """{"playlists":[{"id":1,"title":"P","count":3}],"songs":[$track]}"""
                "/me/playlists" -> """{"items":[{"id":2,"title":"Mine"}]}"""
                "/playlists/2" -> """{"items":[$track]}"""
                "/tracks/7/stream" -> """{"url":"http://$host/a.flac","quality":"flac"}"""
                "/tracks/7/lyric" -> """{"lrc":"[00:00.00]L","translation":"[00:00.00]译"}"""
                else -> null
            }
        }
        val mod = install("platform-source.js", "api.example.com")
        assertTrue("nothing is listed before signing in", catalog.playlists(mod.id).isEmpty())
        assertTrue(requests.isEmpty())

        assertEquals("Neri", harness.manager.login(mod.id, mapOf("user" to "u", "password" to "p"), emptyList()))
        assertEquals("""{"token":"secret"}""", harness.vault.sessions[mod.id])
        assertNull(requests.last().headers["Authorization"])

        val found = catalog.search(mod.id, "周 杰&伦", 1)
        assertTrue(found.hasMore)
        assertEquals("周 杰&伦", requests.last().url.queryParameter("q"))
        assertEquals("Bearer secret", requests.last().headers["Authorization"])
        val first = found.songs.single()
        assertEquals("A / B", first.artist)
        assertEquals(12_000L, first.durationMs)
        assertEquals(listOf("推荐歌单", "新歌"), catalog.explore(mod.id).map { it.title })
        assertEquals("T", catalog.playlistSongs(catalog.playlists(mod.id).single(), 1).songs.single().name)

        val stream = audio.resolve(first, "jymaster")
        assertEquals("lossless", stream.quality)
        assertEquals("flac_hi", requests.last().url.queryParameter("quality"))
        assertEquals("[00:00.00]译", audio.lyrics(first)?.translated)

        harness.manager.setSetting(mod.id, "region", JsonPrimitive("global"))
        catalog.search(mod.id, "q", 1)
        assertEquals("global", requests.last().url.queryParameter("region"))
        harness.manager.logout(mod.id)
        assertEquals("/logout", requests.last().url.encodedPath)
        assertTrue(harness.vault.sessions.isEmpty())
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
        val album = catalog.explore(mod.id).first().playlists.single()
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
        assertThrows(IOException::class.java) { runBlocking { harness.manager.login(mod.id, form, emptyList()) } }
        assertTrue("the host is unreachable until the user enters it", requests.isEmpty())
        assertThrows(IOException::class.java) {
            runBlocking { harness.manager.login(mod.id, form + ("password" to "wrong"), listOf(host)) }
        }
        assertEquals("u", harness.manager.login(mod.id, form, listOf(host)))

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

        harness.manager.logout(mod.id)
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
}
