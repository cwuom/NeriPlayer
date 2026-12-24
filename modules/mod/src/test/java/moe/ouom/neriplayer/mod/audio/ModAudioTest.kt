package moe.ouom.neriplayer.mod.audio

import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModLyricKind
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.extension.ModUnavailableException
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.hook.ModLists
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.text
import okhttp3.OkHttpClient
import okhttp3.Request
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

class ModAudioTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private lateinit var audio: ModAudio
    private lateinit var catalog: ModCatalog
    private val media = ModMedia()
    private val client = OkHttpClient.Builder().addInterceptor(media).addNetworkInterceptor(media.connections)
        .addInterceptor { it.proceed(it.request().newBuilder().header("Cookie", "app-secret").build()) }.build()
    private val netease = SongItem(186016, "晴天", "周杰伦", "Netease叶惠美", 18905, 269_000, "https://p1.music.126.net/a.jpg")

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
        val platforms = FakeLxPlatforms()
        audio = ModAudio(harness.manager, platforms, media, harness.clock::get)
        catalog = ModCatalog(harness.manager, platforms)
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    @Test
    fun ownSourceIsSearchedPlayedAndSung() = runBlocking {
        harness.install(
            neri(
                """
                neri.source({
                  name: 'Demo',
                  qualities: ['standard', 'high'],
                  search: async (query, page) => ({
                    items: [
                      { id: 7, title: query + page, artist: ['a', 'b'], durationMs: 1000.5, coverUrl: 'https://img.example.com/1.jpg' },
                      { id: 8, title: 'leak', coverUrl: 'https://evil.example.org/?secret=1' },
                      { title: 'no id' }, null,
                    ],
                    hasMore: true,
                  }),
                  url: async (song, quality) => ({ url: 'https://cdn.example.com/' + song.id + '-' + quality, headers: { Referer: 'https://a' } }),
                  lyric: async (song) => ({ lyric: '[00:00.00]' + song.title, translated: '[00:00.00]t' }),
                  playlists: async () => [{ id: 'p', title: 'Mine', songCount: 2 }],
                  playlist: async (id) => ({ items: [{ id: 'x', title: id }] }),
                  explore: async () => [{ title: 'Hot', items: [{ id: 'p', title: 'P' }] }, { title: 'New', type: 'songs', items: [{ id: 1, title: 'S' }] }, { title: 'empty' }],
                })
                """.trimIndent(),
                "permission source", "permission network *.example.com"
            )
        )
        val page = catalog.search(ID, "q", 1)
        assertTrue(page.hasMore)
        assertEquals(listOf("q1", "leak"), page.songs.map { it.name })
        val song = page.songs.first()
        assertEquals("a / b", song.artist)
        assertEquals(1000L, song.durationMs)
        assertEquals("https://img.example.com/1.jpg#neri-mod=$ID", song.coverUrl)
        assertEquals("mods and servers see the plain address", "https://img.example.com/1.jpg", ModSongs.describe(song)["coverUrl"].text())
        assertNull("covers obey the host list too", page.songs[1].coverUrl)
        assertEquals(ModSongRef(ID, "7"), ModSongRef.from(song))

        val stream = audio.resolve(song, "hires")
        assertEquals("https://cdn.example.com/7-high#neri-mod=$ID", stream.url)
        assertTrue(stream.playlistUrls.isEmpty())
        assertEquals(ModSongRef(ID, "7").cacheKey("exhigh"), stream.cacheKey)
        assertEquals("a file that was stepped down to can be found again", stream.cacheKey, audio.otherCacheKeys(song, "hires")[1])
        assertEquals("[00:00.00]q1", audio.lyrics(song)?.lyric)
        assertEquals("[00:00.00]t", audio.lyrics(song)?.translated)

        val playlist = catalog.playlists(ID).single()
        assertEquals("p", catalog.playlistSongs(playlist, 1).songs.single().name)
        assertEquals(listOf(1, 0), catalog.explore(ID).sections.map { it.playlists.size })

        harness.manager.setGranted(ID, ModPermission.Source, false)
        assertThrows(ModUnavailableException::class.java) { runBlocking { audio.resolve(song, "standard") } }
        assertNull(audio.lyrics(song))
    }

    @Test
    fun streamsCannotReachInternalOrUndeclaredAddresses() = runBlocking {
        for (url in listOf(
            "https://neri-server.invalid/v1/x/stream/y", "http://192.168.1.1/admin", "http://127.0.0.1:8080/",
            "https://evil.example.org/?data=1", "file:///data/data/x", "", "not a url"
        )) {
            harness.install(
                neri("neri.source({ name: 'Demo', url: async () => '$url' })", "permission source", "permission network *.example.com 192.168.1.1 127.0.0.1:8080")
            )
            val song = SongItem(1, "n", "a", "b", 0, 0, null, ModSongRef(ID, "1").mediaUri)
            assertThrows(url, IOException::class.java) { runBlocking { audio.resolve(song, "standard") } }
        }
    }

    @Test
    fun headersFollowOnlyTheirOwnAddress() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            repeat(2) { server.enqueue(MockResponse()) }
            val media = server.url("/a.mp3").toString()
            harness.install(
                neri(
                    "neri.source({ name: 'D', url: async () => ({ url: '$media', headers: { Referer: 'https://r', Range: 'bytes=0-1', 'Bad Name': 'x', 'X-Bad': 'a\\nb' } }) })",
                    "permission source", "permission network *", "permission network.lan"
                )
            )
            val song = SongItem(1, "n", "a", "b", 0, 0, null, ModSongRef(ID, "1").mediaUri)
            listOf(audio.resolve(song, "standard").url, media).forEach(::load)
            val first = server.takeRequest().headers
            assertEquals("https://r", first["Referer"])
            assertNull(first["Range"])
            assertNull(first["X-Bad"])
            assertNull("platform cookies stay in the app", first["Cookie"])
            val other = server.takeRequest().headers
            assertNull(other["Referer"])
            assertEquals("requests of the app itself are left alone", "app-secret", other["Cookie"])
        }
    }

    private fun load(url: String) = client.newCall(Request.Builder().url(url).build()).execute().use { it.code }

    @Test
    fun mediaStaysInsideTheReachOfItsMod() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val song = SongItem(1, "n", "a", "b", 0, 0, null, ModSongRef(ID, "1").mediaUri)
            suspend fun play(vararg permissions: String): String {
                val script = "neri.source({ name: 'D', url: async () => 'http://localhost:${server.port}/a.mp3' })"
                harness.install(neri(script, "permission source", *permissions))
                return audio.resolve(song, "standard").url
            }
            fun redirectTo(host: String) =
                server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://$host:${server.port}/b.mp3").build())

            val url = play("permission network localhost:${server.port}", "permission network.lan")
            redirectTo("127.0.0.1")
            assertThrows("the target is not in the list", IOException::class.java) { load(url) }
            assertEquals(1, server.requestCount)
            assertTrue("127.0.0.1" in harness.log(ID))

            play("permission network localhost:${server.port} 127.0.0.1:${server.port}", "permission network.lan")
            redirectTo("127.0.0.1")
            server.enqueue(MockResponse())
            assertEquals(200, load(url))
            assertEquals(3, server.requestCount)

            harness.manager.setGranted(ID, ModPermission.LocalNetwork, false)
            assertThrows("the permission was taken back", IOException::class.java) { load(url) }
            assertEquals(3, server.requestCount)
        }
    }

    /** 记住的地址数目有限，挤掉以后仍然要认得出是哪个模组的 */
    @Test
    fun anAddressKeepsItsOwnerHoweverManyFollow() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val song = SongItem(1, "n", "a", "b", 0, 0, null, ModSongRef(ID, "1").mediaUri)
            val base = "http://localhost:${server.port}"
            harness.install(neri(
                """
                let round = 0
                neri.source({ name: 'D', url: async () => {
                  const from = 1000 * round++
                  return { url: '$base/a.m3u8?' + from, urls: Array.from({ length: 1000 }, (_, i) => '$base/' + (from + i)) }
                } })
                """.trimIndent(),
                "permission source", "permission network localhost:${server.port}", "permission network.lan"
            ))
            val first = audio.resolve(song, "standard")
            assertEquals(15, first.candidateUrls.size)
            assertEquals(setOf(first.url), first.playlistUrls)
            repeat(40) { audio.resolve(song, "standard") }

            harness.manager.setGranted(ID, ModPermission.LocalNetwork, false)
            assertThrows("the permission was taken back", IOException::class.java) { load(first.candidateUrls.first()) }
            assertEquals(0, server.requestCount)
        }
    }

    /** 播放器把列表地址的片段带到每个分片上，见 OwnedMediaSourceFactory */
    @Test
    fun whatAPlaylistListsStaysInsideTheReachOfItsMod() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val song = SongItem(1, "n", "a", "b", 0, 0, null, ModSongRef(ID, "1").mediaUri)
            suspend fun play(answer: String): String {
                harness.install(neri(
                    "neri.source({ name: 'D', url: async () => ($answer) })",
                    "permission source", "permission network localhost:${server.port}", "permission network.lan"
                ))
                return audio.resolve(song, "standard").url
            }
            val base = "http://localhost:${server.port}"
            val list = play("{ url: '$base/live.%6D3u8?a=1#mine', headers: { Referer: 'https://r' } }")
            assertEquals("$base/live.%6D3u8?a=1#neri-mod-list=$ID", list)
            assertEquals("$base/live#neri-mod-list=$ID", play("{ url: '$base/live', mimeType: 'application/x-mpegURL' }"))
            assertEquals("$base/a.mp3#neri-mod=$ID", play("'$base/a.mp3'"))

            play("{ url: '$list', headers: { Referer: 'https://r' } }")
            repeat(2) { server.enqueue(MockResponse()) }
            assertEquals(200, load(list))
            assertEquals("https://r", server.takeRequest().headers["Referer"])
            val mark = list.substringAfter('#')
            assertEquals(200, load("$base/1.ts#$mark"))
            val segment = server.takeRequest().headers
            assertNull(segment["Referer"])
            assertNull("platform cookies stay in the app", segment["Cookie"])

            assertThrows("the host is not in the list", IOException::class.java) { load("http://127.0.0.1:${server.port}/2.ts#$mark") }
            assertTrue("127.0.0.1" in harness.log(ID))
            harness.manager.setGranted(ID, ModPermission.LocalNetwork, false)
            assertThrows("the permission was taken back", IOException::class.java) { load("$base/3.ts#$mark") }
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun coversAreCheckedEvenAfterARestart() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse())
            val cover = ModMedia.markOwner("http://localhost:${server.port}/a.jpg", ID)
            assertThrows("the mod is gone and the address is at home", IOException::class.java) { load(cover) }
            assertEquals(0, server.requestCount)
            assertEquals(200, load(cover.substringBefore('#')))
        }
    }

    @Test
    fun hooksChangeLyricsAndSearchWithinTheirLimits() = runBlocking {
        harness.install(
            neri(
                """
                neri.hook('lyrics.load', ({ kind, lyric }) => kind === 'original' ? lyric + '!' : undefined)
                neri.hook('search.results', ({ items }) => ({ items: [...items.filter((s) => s.title !== 'ad').reverse().map((s) => ({ ...s, title: s.title + '*' })), { id: '99', title: 'injected' }] }))
                neri.hook('playback.resolve', ({ song, reason }) => song.title === '晴天' && reason === 'play' ? { url: 'https://cdn.example.com/x', quality: 'lossless' } : undefined)
                """.trimIndent(),
                "permission lyrics.modify", "permission search.modify", "permission playback.modify", "permission network *.example.com"
            )
        )
        assertEquals("a!", audio.changeLyrics(netease, ModLyricKind.Original, "a"))
        assertNull(audio.changeLyrics(netease, ModLyricKind.Translation, "a"))
        val songs = listOf("one", "ad", "two").mapIndexed { index, name -> netease.copy(id = index.toLong(), name = name) }
        val changed = ModLists(harness.manager).search("netease", "q", songs)
        assertEquals(listOf("two*", "one*"), changed.map { it.name })
        assertEquals(songs[2].id, changed.first().id)
        assertEquals("lossless", audio.replace(netease, "standard", unavailable = false)?.quality)
        assertNull(audio.replace(netease, "standard", unavailable = true))
        assertNull(audio.replace(netease.copy(name = "other"), "standard", unavailable = false))
    }

    @Test
    fun modsNeverSeeLocalPathsOrServerAddresses() {
        val local = netease.copy(mediaUri = "content://media/1", localFilePath = "/storage/emulated/0/Music/a.mp3", coverUrl = "content://cover")
        val server = netease.copy(channelId = "subsonic", mediaUri = "neri-server://uuid/song/x", coverUrl = "https://neri-server.invalid/v1/a/cover/b")
        for ((song, source) in listOf(local to "local", server to "server")) {
            val text = ModSongs.describe(song)
            assertEquals(source, text["source"].text())
            assertFalse(text.toString(), listOf("storage", "content:", "neri-server", "uuid").any { it in text.toString() })
        }
        val described = ModSongs.describe(netease).jsonObject
        assertEquals("186016", described["id"].text())
        assertEquals("叶惠美", described["album"].text())
        assertEquals("youtube", ModSongs.sourceOf(netease.copy(channelId = "youtubeMusic")))
        assertEquals("bilibili", ModSongs.sourceOf(netease.copy(album = "Bilibili|123")))
    }

    @Test
    fun qualityFallsDownwardsOnly() {
        assertEquals(ModQuality.HiRes, ModQuality.ofPreference("jymaster"))
        assertEquals(ModQuality.High, ModQuality.ofPreference("higher"))
        assertEquals(listOf(ModQuality.High, ModQuality.Standard), ModQuality.candidates(ModQuality.Lossless) { it <= ModQuality.High })
        assertEquals(listOf(ModQuality.Lossless), ModQuality.candidates(ModQuality.Standard) { it >= ModQuality.Lossless })
        assertEquals("61:01", LxMusicInfo.interval(3_661_000))
    }
}
