package moe.ouom.neriplayer.kmp

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.engine.lyrics.LyricFinder
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.comments.BiliComments
import moe.ouom.neriplayer.kmp.comments.CommentSort
import moe.ouom.neriplayer.kmp.comments.NeteaseComments
import moe.ouom.neriplayer.kmp.comments.SongComments
import moe.ouom.neriplayer.kmp.lyrics.LyricsAssembler
import moe.ouom.neriplayer.kmp.lyrics.NeteaseLyricSearch
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.SearchKind
import moe.ouom.neriplayer.kmp.net.createPlatformHttpTransport
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.NeteaseDiscovery
import moe.ouom.neriplayer.kmp.netease.NeteaseEpisodes
import moe.ouom.neriplayer.kmp.netease.NeteaseLibrary
import moe.ouom.neriplayer.kmp.netease.NeteasePodcasts
import moe.ouom.neriplayer.kmp.netease.NeteaseSongFacts
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport
import moe.ouom.neriplayer.kmp.youtube.YouTubeApi
import moe.ouom.neriplayer.platform.netease.recommend.NeteaseRoamingModes
import org.junit.Assume.assumeTrue

/** 真的连平台，默认跳过；检查接口有没有变时设 NERI_LIVE=1 再跑 */
class LiveServicesTest {
    private val http = createPlatformHttpTransport()

    private fun live(name: String, block: suspend () -> Unit) {
        assumeTrue("没有设置 NERI_LIVE=1", System.getenv("NERI_LIVE") == "1")
        runBlocking { block() }
        println("live ok: $name")
    }

    /** 设了 NERI_LIVE_OUT 时把地址写成一行 JSON，交给 app/harness 实际播放 */
    private fun report(label: String, stream: ResolvedStream) {
        System.getenv("NERI_LIVE_OUT")?.let { path ->
            val line = buildJsonObject {
                put("key", "$label:${stream.cacheKey}")
                put("url", stream.url)
                put("ext", stream.fileExtension)
                stream.mimeType?.let { put("mime", it) }
                putJsonObject("headers") { stream.headers.forEach { (name, value) -> put(name, value) } }
            }
            synchronized(LiveServicesTest::class) { File(path).appendText("$line\n") }
        }
        println("$label ${stream.mimeType} ${stream.bitrateKbps}kbps ${stream.contentLength}B preview=${stream.isPreview} host=${stream.url.substringAfter("//").substringBefore('/')}")
    }

    @Test
    fun netease() = live("netease") {
        val api = NeteaseApi(NeteaseTransport(http))
        SearchKind.entries.forEach { kind ->
            val page = api.search("周杰伦", kind, 0)
            println("search $kind songs=${page.songs.size} collections=${page.collections.size} more=${page.hasMore}")
            assertTrue(page.songs.isNotEmpty() || page.collections.isNotEmpty())
        }
        val charts = api.charts()
        val chart = api.playlist(charts.first())
        println("chart highlights=${charts.take(6).map { it.title to it.highlights }}")
        assertTrue(charts.first().highlights.isNotEmpty())
        println("charts=${charts.size} first=${chart.ref.title} songs=${chart.songs.size} ref count=${chart.ref.trackCount}")
        println("recommended=${api.recommendedPlaylists().size} new=${api.newSongs().size}")
        val stream = chart.songs.take(10).firstNotNullOf { runCatching { api.resolve(it, AudioQuality.HIGH) }.getOrNull() }
        report("netease", stream)
        runCatching { api.resolve(chart.songs.first(), AudioQuality.LOSSLESS) }.onSuccess { report("netease-lossless", it) }.onFailure { println("lossless: $it") }
        val lyrics = LyricsAssembler.fromNetease(api.lyrics("1901371647"))
        println("lyrics lines=${lyrics.lines.size} word=${lyrics.hasWordTiming} translation=${lyrics.hasTranslation}")
        assertTrue(lyrics.lines.isNotEmpty())
    }

    @Test
    fun neteaseDiscovery() = live("netease discovery") {
        val api = NeteaseDiscovery(NeteaseTransport(http))
        suspend fun <T> probe(name: String, block: suspend () -> List<T>) {
            val result = runCatching { block() }
            println("$name ${result.map { "${it.size} ${it.firstOrNull()}" }.getOrElse { it.toString() }}".take(260))
            assertTrue(result.getOrNull().orEmpty().isNotEmpty(), name)
        }
        probe("hot") { api.hotSearches() }
        probe("suggest") { api.suggestions("周杰") }
        listOf("华语", "学习", "轻音乐", "ACG", "欧美", "摇滚").forEach { probe("category $it") { api.playlists(it, 1).collections } }
        probe("albums") { api.newAlbums() }
        probe("artists") { api.hotArtists() }
        probe("similar") { api.similarSongs("1901371647") }
    }

    /** 不登录就能用的部分；云盘、收藏的专辑和稍后再看要账号，只能靠解析测试 */
    @Test
    fun neteaseLibrary() = live("netease library") {
        val transport = NeteaseTransport(http)
        val api = NeteaseLibrary(transport)
        println("radar=${api.radarPlaylists().map { it.title to it.trackCount }}")
        println("selected=${api.selectedPlaylists().size}")
        println("soaring=${NeteaseApi(transport).playlist(NeteaseLibrary.SOARING).songs.size}")
        listOf("DEFAULT", "EXPLORE", "RAINY").forEach { id ->
            println("roaming $id=" + runCatching { api.roaming(NeteaseRoamingModes.byId(id)!!).map { it.title } }.getOrElse { it.toString() })
        }
        val facts = NeteaseSongFacts(transport)
        listOf("1901371647", "186016").forEach { id ->
            val found = facts.facts(id)
            println("song $id chorus=${facts.chorus(id)} tags=${found?.tags} genres=${found?.genres} bpm=${found?.bpm}")
        }
        assertTrue(facts.facts("186016")?.genres.orEmpty().isNotEmpty())
    }

    @Test
    fun bilibili() = live("bilibili") {
        val api = BiliApi(http)
        val found = api.search("周杰伦", 0)
        println("search songs=${found.songs.size} more=${found.hasMore}")
        println("hot=${api.hotVideos().size}")
        report("bilibili", api.resolve(found.songs.first(), AudioQuality.HIGH))
    }

    @Test
    fun comments() = live("comments") {
        val source = SongComments(NeteaseComments(NeteaseTransport(http)), BiliComments(BiliApi(http)))
        for (target in listOf(song("186016"), song("BV17x411w7KC", platform = Platform.BILIBILI))) {
            for (sort in source.sorts(target)) {
                val first = source.page(target, sort, 1, null)
                val second = if (first.hasMore) source.page(target, sort, 2, first.cursor) else null
                println("${target.platform} $sort total=${first.total} first=${first.comments.size} second=${second?.comments?.size} overlap=${second?.comments?.count { next -> first.comments.any { it.id == next.id } }}")
            }
            val busy = source.page(target, CommentSort.HOT, 1, null).comments.maxBy { it.replyCount }
            println("${target.platform} replies=${source.replies(target, busy.id, 1, null).comments.size} of ${busy.replyCount}")
        }
    }

    /** 换一个什么都没记住的去找，要找回同一期 */
    @Test
    fun episodeComments() = live("episode comments") {
        val transport = NeteaseTransport(http)
        val seen = NeteaseEpisodes(transport)
        val podcasts = NeteasePodcasts(transport, seen)
        val show = podcasts.hot().first { it.trackCount > 5 }
        val listed = podcasts.programs(show.id, 0).songs
        for (episode in listOf(listed.first(), listed.last())) {
            val comments = NeteaseComments(transport)
            assertEquals(NeteaseComments(transport, seen).thread(episode), comments.thread(episode))
            println("episode ${episode.id} of ${show.trackCount}: ${comments.thread(episode)} total=${comments.page(episode, CommentSort.HOT, 1, null).total}")
        }
        assertEquals("R_SO_4_186016", NeteaseComments(transport).thread(song("186016")))
    }

    @Test
    fun youtube() = live("youtube") {
        val api = YouTubeApi(http)
        val found = api.search("Coldplay Yellow", null)
        println("search songs=${found.songs.size} cursor=${found.cursor != null} first=${found.songs.firstOrNull()}")
        report("youtube", api.resolve(found.songs.first(), AudioQuality.HIGH))
    }

    @Test
    fun lyricSources() = live("lyrics") {
        val finder = LyricFinder(NeteaseLyricSearch(NeteaseApi(NeteaseTransport(http))))
        val request = EditableLyricMatchRequest(
            keyword = "Yellow Coldplay", trackName = "Yellow", artistName = "Coldplay", albumName = "Parachutes", durationMs = 266_000,
            preferWordTimed = true, sources = EditableLyricMatchSource.entries.toSet()
        )
        val found = finder.search(request)
        found.forEach { match ->
            val lyrics = LyricsAssembler.fromText(match.candidate.lyrics, 266_000, match.candidate.translatedLyrics)
            println("${match.candidate.source} ${match.confidence} ${match.score} ${match.candidate.title}/${match.candidate.artist} lines=${lyrics.lines.size} words=${lyrics.hasWordTiming} translated=${lyrics.hasTranslation}")
        }
        LyricFinder.AUTOMATIC_ORDER.forEach { source -> println("best $source -> ${finder.best(request, listOf(source))?.candidate?.title}") }
        println("amll ${finder.wordTimed("Yellow", "Coldplay", 266_000)?.length}")
        val sources = found.map { it.candidate.source }.toSet()
        assertTrue(sources.containsAll(LyricFinder.AUTOMATIC_ORDER), "only $sources")
    }
}
