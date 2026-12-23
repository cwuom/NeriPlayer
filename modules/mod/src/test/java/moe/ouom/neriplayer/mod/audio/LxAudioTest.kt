package moe.ouom.neriplayer.mod.audio

import java.io.IOException
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModLyrics
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.extension.ModUnavailableException
import moe.ouom.neriplayer.mod.BundledMods
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.plain
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.LxMode
import moe.ouom.neriplayer.mod.text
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

/** 应用自己的搜索。[found] 是每个平台上能对上的那首 */
internal class FakeLxPlatforms : LxPlatforms {
    val searched = CopyOnWriteArrayList<String>()
    val found = mutableMapOf<LxPlatform, LxSongId>()
    var pages = emptyList<List<SongItem>>()

    override suspend fun find(platform: LxPlatform, song: SongItem): LxSongId? {
        searched += "${platform.id}:${song.name}"
        return found[platform]
    }

    override suspend fun search(platform: LxPlatform, query: String, page: Int): List<SongItem> =
        pages.getOrNull(page - 1).orEmpty()

    override suspend fun lyrics(platform: LxPlatform, id: LxSongId, song: SongItem): ModLyrics =
        if (platform == LxPlatform.Kugou) throw IOException("offline") else ModLyrics("[00:00.00]${id.songmid}")
}

class LxAudioTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private lateinit var audio: ModAudio
    private val platforms = FakeLxPlatforms().apply {
        found[LxPlatform.QQMusic] = LxSongId("0039MnYb0qxYhV", mediaMid = "media")
    }
    private val netease = SongItem(186016, "晴天", "周杰伦 / 群星", "Netease叶惠美", 18905, 269_000, "https://p1.music.126.net/a.jpg")

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
        audio = ModAudio(harness.manager, platforms, ModMedia(), harness.clock::get)
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private suspend fun install(sources: String, handler: String, name: String = "lx test"): InstalledMod = harness.install(
        """
        /**
         * @name $name
         */
        lx.on('request', async ({ source, info }) => { $handler })
        lx.send('inited', { sources: { $sources } })
        """.trimIndent()
    )

    private fun source(id: String, vararg qualities: String) =
        "$id: { type: 'music', actions: ['musicUrl'], qualitys: [${qualities.joinToString { "'$it'" }}] }"

    private fun echoed(url: String): JsonObject =
        Json.parseToJsonElement(URLDecoder.decode(checkNotNull(plain(url)).substringAfterLast('/'), "UTF-8")).jsonObject

    @Test
    fun scriptReplacesAnUnavailableNeteaseSong() = runBlocking<Unit> {
        val mod = install(
            source("wy", "128k", "320k", "flac"),
            """
            const { songmid, name, singer, interval, albumName, _types } = info.musicInfo
            if (info.type === 'flac') throw new Error('no flac')
            return 'https://cdn.example.com/' + encodeURIComponent([typeof songmid, songmid, name, singer, interval, albumName, 'flac' in _types, info.type].join(','))
            """
        )
        assertFalse(audio.canReplace(netease, unavailable = false))
        assertTrue(audio.canReplace(netease, unavailable = true))
        val stream = checkNotNull(audio.replace(netease, "hires", unavailable = true))
        assertEquals(
            "number,186016,晴天,周杰伦、群星,04:29,叶惠美,true,320k",
            URLDecoder.decode(checkNotNull(plain(stream.url)).substringAfterLast('/'), "UTF-8")
        )
        assertEquals("exhigh", stream.quality)
        assertEquals("mod-lx-wy-netease-186016-exhigh", stream.cacheKey)
        assertEquals("the cover badge names the script", "lx test", stream.audioInfo().sourceName)
        assertTrue("no flac" in harness.log(mod.id))

        harness.manager.setLxMode(mod.id, LxMode.Always)
        assertTrue(audio.canReplace(netease, unavailable = false))
        harness.manager.setEnabled(mod.id, false)
        assertFalse(audio.canReplace(netease, unavailable = true))
    }

    /** 真机上遇到的情况：最高音质一直没有回音，要等很久才轮到能用的 */
    @Test
    fun aSilentQualityDoesNotHoldUpTheOthers() = runBlocking<Unit> {
        install(
            source("wy", "320k", "flac"),
            "if (info.type === 'flac') await new Promise(() => {}); return 'https://a.example.com/' + info.type"
        )
        val started = System.nanoTime()
        assertEquals("https://a.example.com/320k", plain(audio.replace(netease, "lossless", unavailable = true)?.url))
        val elapsed = (System.nanoTime() - started) / 1_000_000
        assertTrue("took $elapsed ms", elapsed < 6_000)
    }

    @Test
    fun simultaneousQuestionsAboutOneSongAreAskedOnce() = runBlocking<Unit> {
        install(
            source("wy", "320k"),
            "globalThis.asked = (globalThis.asked || 0) + 1; await new Promise((done) => setTimeout(done, 300)); return 'https://a.example.com/' + globalThis.asked"
        )
        val answers = List(3) { async { plain(audio.replace(netease, "exhigh", unavailable = true)?.url) } }.map { it.await() }
        assertEquals(List(3) { "https://a.example.com/1" }, answers)
    }

    @Test
    fun otherPlatformsAreMatchedOnceAndOnlyWhenNeeded() = runBlocking<Unit> {
        install(
            source("tx", "320k") + "," + source("kg", "128k"),
            "return source === 'tx' && info.musicInfo.strMediaMid === 'media' ? 'https://a.example.com/' + info.musicInfo.songmid : 'x'"
        )
        repeat(2) {
            assertEquals("https://a.example.com/0039MnYb0qxYhV", plain(audio.replace(netease, "exhigh", true)?.url))
        }
        assertEquals(listOf("tx:晴天"), platforms.searched)

        val unknown = netease.copy(id = 2, name = "没有这首")
        platforms.found.clear()
        repeat(2) { assertNull(audio.replace(unknown, "exhigh", true)) }
        assertEquals(listOf("tx:晴天", "tx:没有这首", "kg:没有这首"), platforms.searched)
        harness.clock.addAndGet(11 * 60 * 1000)
        assertNull(audio.replace(unknown, "exhigh", true))
        assertEquals(5, platforms.searched.size)
        assertNull(audio.replace(netease.copy(channelId = "bilibili", audioId = "BV1"), "exhigh", true))
    }

    /** 字段对照洛雪移动版的 toOldMusicInfo */
    @Test
    fun songsFoundInExplorePlayThroughAnyScriptThatKnowsTheirPlatform() = runBlocking<Unit> {
        val qq = LxSongRef(
            LxPlatform.QQMusic, LxSongId("0039MnYb0qxYhV", "000MkMni19ClKG", songId = "97773", mediaMid = "001", albumMid = "000MkMni19ClKG")
        ).song("晴天", "周杰伦", "叶惠美", 269_000, null)
        val kugou = LxSongRef(
            LxPlatform.Kugou, LxSongId("32218352", "960399", hash = "LOW", hashes = mapOf("320k" to "HIGH"), albumAudioId = "32100650")
        ).song("晴天", "周杰伦", "叶惠美", 269_000, "https://imge.kugou.com/a.jpg")
        assertEquals(BundledMods.LX_HOST, ModSongRef.from(qq)?.modId)
        assertThrows(ModUnavailableException::class.java) { runBlocking { audio.resolve(qq, "exhigh") } }

        val mod = install(
            source("tx", "128k", "320k") + "," + source("kg", "128k", "320k"),
            "return 'https://a.example.com/' + encodeURIComponent(JSON.stringify(info.musicInfo))"
        )
        val stream = audio.resolve(qq, "exhigh")
        assertEquals(ModSongRef.from(qq)?.cacheKey("exhigh"), stream.cacheKey)
        val qqInfo = echoed(stream.url)
        assertEquals(
            listOf("0039MnYb0qxYhV", "97773", "001", "000MkMni19ClKG", "000MkMni19ClKG", "tx", ""),
            listOf("songmid", "songId", "strMediaMid", "albumMid", "albumId", "source", "img").map { qqInfo[it].text() }
        )
        assertFalse("numbers stay numbers", qqInfo["songId"].toString().startsWith("\""))
        val kugouInfo = echoed(audio.resolve(kugou, "exhigh").url)
        assertEquals(
            listOf("32218352", "LOW", "32100650", "960399", "https://imge.kugou.com/a.jpg"),
            listOf("songmid", "hash", "albumAudioId", "albumId", "img").map { kugouInfo[it].text() }
        )
        assertEquals("HIGH", kugouInfo["_types"]?.jsonObject?.get("320k")?.jsonObject?.get("hash").text())
        assertEquals("LOW", kugouInfo["types"]?.jsonArray?.first()?.jsonObject?.get("hash").text())

        assertEquals("[00:00.00]0039MnYb0qxYhV", audio.lyrics(qq)?.lyric)
        assertNull("falls back to matching by title", audio.lyrics(kugou))
        harness.manager.setEnabled(mod.id, false)
        assertThrows(ModUnavailableException::class.java) { runBlocking { audio.resolve(qq, "exhigh") } }
    }

    @Test
    fun failureOfAnExploreSongNamesTheScript() = runBlocking<Unit> {
        install(source("tx", "128k"), "throw new Error('busy')", name = "星尘")
        val song = LxSongRef(LxPlatform.QQMusic, LxSongId("mid")).song("t", "a", "b", 1_000, null)
        val error = assertThrows(IOException::class.java) { runBlocking { audio.resolve(song, "exhigh") } }
        assertTrue(error.message, "星尘" in error.message.orEmpty())
        assertNull("another mod's song", LxSongRef.from(song.copy(mediaUri = ModSongRef("com.example.a", "tx:{}").mediaUri, audioId = null)))
        for (broken in listOf("tx:oops", "kw:{\"songmid\":\"1\"}", "tx")) {
            val ref = ModSongRef(BundledMods.LX_HOST, broken)
            assertNull(broken, LxSongRef.from(song.copy(mediaUri = ref.mediaUri, audioId = ref.audioId)))
        }
    }

    @Test
    fun platformsAreSearchedPageByPage() = runBlocking<Unit> {
        val catalog = ModCatalog(harness.manager, platforms)
        val songs = List(3) { LxSongRef(LxPlatform.Kugou, LxSongId("$it")).song("s$it", "a", "b", 1_000, null) }
        platforms.pages = listOf(songs + songs.first())
        val page = catalog.search(LxPlatform.Kugou.sourceId, "q", 1)
        assertEquals(songs, page.songs)
        assertTrue(page.hasMore)
        assertFalse(catalog.search(LxPlatform.Kugou.sourceId, "q", 2).hasMore)
        assertEquals(LxPlatform.Kugou, LxPlatform.ofSource("neri.lx/kg"))
        assertNull(LxPlatform.ofSource("com.example.a"))
    }
}
