package moe.ouom.neriplayer.kmp

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.engine.lyrics.LyricFinder
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.lyrics.LyricPreferences
import moe.ouom.neriplayer.kmp.lyrics.LyricSource
import moe.ouom.neriplayer.kmp.lyrics.Lyrics
import moe.ouom.neriplayer.kmp.lyrics.LyricsRepository
import moe.ouom.neriplayer.kmp.lyrics.NeteaseLyricSearch
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.LenientJson
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/** 一时没读到时顶上来的歌词照常显示，但以后要能换回本来该有的那份 */
class LyricsCacheTest {
    private val down = mutableSetOf<String>()
    private var searches = 0
    private val site = FakeHttp { request ->
        if (down.any { it in request.url }) throw NeriException(ErrorKind.OFFLINE, "no network")
        fun cues(text: String) = """{"body":[{"from":1.0,"to":3.0,"content":"$text"},{"from":3.0,"to":5.0,"content":"$text 2"}]}"""
        when {
            "/nav" in request.url -> """{"code":0,"data":{"wbi_img":{"img_url":"https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png","sub_url":"https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"}}}"""
            "pagelist" in request.url -> """{"code":0,"data":[{"cid":7}]}"""
            "ja.json" in request.url -> cues("日本語の字幕")
            "zh.json" in request.url -> cues("中文字幕")
            "en.json" in request.url -> cues("English subtitles")
            "player/wbi/v2" in request.url -> """{"code":0,"data":{"subtitle":{"subtitles":[$tracks]}}}"""
            "cloudsearch" in request.url -> """{"code":200,"result":{"songCount":1,"songs":[{"id":5,"name":"晴天","ar":[{"id":1,"name":"周杰伦"}],"al":{"id":2,"name":"叶惠美"},"dt":200000}]}}""".also { searches++ }
            else -> """{"code":200,"lrc":{"lyric":"$own"}}"""
        }
    }
    private var own = "[00:01.00]别家的词\\n[00:04.50]第二句"
    private var tracks = """{"id":1,"lan":"ja","lan_doc":"日本語","subtitle_url":"//aisubtitle.hdslb.com/ja.json"},{"id":2,"lan":"zh-Hans","lan_doc":"中文","subtitle_url":"//aisubtitle.hdslb.com/zh.json"}"""

    /** 网易云以外的各家：[down] 里有 others 时连不上，否则都说没有 */
    private val others = OkHttpClient.Builder().dns { throw IOException("no network") }.addInterceptor { chain ->
        // 真断网时是查地址那一步出错，在这里就抛的话，数有几个没答复的那一层看不到
        if ("others" in down) chain.proceed(chain.request())
        else Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("").body("".toResponseBody()).build()
    }.build()
    private val device = Device("手机") { 1_790_000_000_000L }
    private val netease = NeteaseApi(NeteaseTransport(site))
    private val bili = BiliApi(site)
    private val video = Song(Platform.BILIBILI, "BV1xx411c7mD", "晴天", "周杰伦", durationMs = 200_000)

    /** 重启一次应用：内存里记着的都没了，存下的还在 */
    private fun opened(preferences: LyricPreferences = LyricPreferences()) =
        LyricsRepository(device.context.database, netease, bili, SongEditStore(device.context), LyricFinder(NeteaseLyricSearch(netease), others))
            .also { it.preferences = preferences }

    private suspend fun signIn() = bili.setCookies(mapOf("SESSDATA" to "test"))
    private suspend fun LyricsRepository.read(song: Song = video): Lyrics = load(song, null)
    private val Lyrics.first: String? get() = lines.firstOrNull()?.text

    /** 以前的版本不记是不是顶上来的 */
    private suspend fun forgetWhy() = device.context.database.transaction {
        execute("UPDATE lyrics_cache SET payload = json_remove(payload, '$.gap')")
    }

    @Test
    fun signingInBringsTheSubtitles() = runBlocking {
        val lyrics = opened()
        assertEquals(LyricSource.NETEASE, lyrics.read().source)
        val asked = searches
        assertEquals(LyricSource.NETEASE, lyrics.read().source)
        assertEquals(asked, searches, "没登录时不用反复去找")
        signIn()
        assertEquals("中文字幕", lyrics.read().first)
    }

    @Test
    fun aFailedSubtitleRequestIsAskedAgain() = runBlocking {
        signIn()
        down += "player/wbi/v2"
        assertEquals(LyricSource.NETEASE, opened().read().source)
        down.clear()
        assertEquals("中文字幕", opened().read().first)
        // 以后没有网也还是它
        down += listOf("http", "others")
        assertEquals("中文字幕", opened().read().first)
    }

    /** 想要的那条没读到，别的语言顶上；译文没读到，只有原文 */
    @Test
    fun aMissingTrackIsAskedAgain() = runBlocking {
        signIn()
        down += "zh.json"
        assertEquals("日本語の字幕", opened().read().first)
        down.clear()
        assertEquals("中文字幕", opened().read().first)

        val japanese = LyricPreferences(subtitleLanguage = "ja")
        down += "zh.json"
        assertEquals(listOf("日本語の字幕" to null), opened(japanese).read().lines.take(1).map { it.text to it.translation })
        down.clear()
        assertEquals(listOf("日本語の字幕" to "中文字幕"), opened(japanese).read().lines.take(1).map { it.text to it.translation })
        // 读全了的那份不会被后来缺一截的换掉
        down += "zh.json"
        assertTrue(opened(japanese).read().hasTranslation)
    }

    /** 顶上来的也分好坏：更合适的读到了就换，读不到时不换回更差的 */
    @Test
    fun aBetterStandInReplacesAWorseOne() = runBlocking {
        signIn()
        tracks += """,{"id":3,"lan":"en-US","lan_doc":"English","subtitle_url":"//aisubtitle.hdslb.com/en.json"}"""
        val japanese = LyricPreferences(subtitleLanguage = "ja")
        for ((missing, shown) in listOf(
            listOf("ja.json", "zh.json") to "English subtitles", listOf("ja.json") to "中文字幕",
            listOf("ja.json", "zh.json") to "中文字幕", emptyList<String>() to "日本語の字幕", listOf("ja.json") to "日本語の字幕"
        )) {
            down.clear()
            down += missing
            assertEquals(shown, opened(japanese).read().first, "$missing")
        }
    }

    /** 旧版本存下的就是最该用的那条，这次它没读到、换别的字幕顶上，不能把它换掉 */
    @Test
    fun anOldSubtitleIsNotReplacedByAStandIn() = runBlocking {
        signIn()
        tracks = """{"id":1,"lan":"zh-Hans","lan_doc":"中文","subtitle_url":"//aisubtitle.hdslb.com/zh.json"},{"id":2,"lan":"zh-Hant","lan_doc":"中文（繁體）","subtitle_url":"//aisubtitle.hdslb.com/ja.json"}"""
        assertEquals("中文字幕", opened().read().first)
        forgetWhy()
        down += "zh.json"
        assertEquals("中文字幕", opened().read().first)
        // 后来没有网，看到的也还是它
        down += listOf("http", "others")
        assertEquals("中文字幕", opened().read().first)
    }

    @Test
    fun thePreferredSourceComesBack() = runBlocking {
        signIn()
        val wanted = LyricPreferences(source = LyricSource.NETEASE)
        down += "music.163.com"
        val lyrics = opened(wanted)
        assertEquals(LyricSource.SUBTITLE, lyrics.read().source)
        down.clear()
        lyrics.networkReturned()
        assertEquals(LyricSource.NETEASE, lyrics.read().source)
    }

    /** 没有网时找过一次，恢复以后不用等十分钟；真的哪里都没有的，不用反复去问 */
    @Test
    fun comingBackOnlineAsksAgainAtOnce() = runBlocking {
        val local = Song(Platform.LOCAL, "a", "晴天", "周杰伦", durationMs = 200_000)
        val lyrics = opened()
        down += listOf("http", "others")
        assertTrue(lyrics.read(local).lines.isEmpty())
        assertTrue(lyrics.isUnanswered(local), "没有网，不代表这首歌没有歌词")
        down.clear()
        lyrics.networkReturned()
        assertEquals("别家的词", lyrics.read(local).first)

        val unknown = local.copy(id = "b", title = "没人知道的歌")
        assertTrue(lyrics.read(unknown).lines.isEmpty())
        assertFalse(lyrics.isUnanswered(unknown))
        val asked = searches
        lyrics.networkReturned()
        assertTrue(lyrics.read(unknown).lines.isEmpty())
        assertEquals(asked, searches)
    }

    /** 平台说没有歌词，逐字词库却没连上，这时还说不准 */
    @Test
    fun aSongWithoutLyricsIsSettledOnceEveryoneAnswered() = runBlocking {
        own = ""
        val lyrics = opened(LyricPreferences(usesAmll = true, prefersWordTimed = true))
        down += "others"
        assertTrue(lyrics.read(song("9")).lines.isEmpty())
        assertTrue(lyrics.isUnanswered(song("9")))
        down.clear()
        lyrics.networkReturned()
        assertTrue(lyrics.read(song("9")).lines.isEmpty())
        assertFalse(lyrics.isUnanswered(song("9")))
    }

    /** 已经被旧版本存错的，不清缓存也能换过来；换不到时还给原来的 */
    @Test
    fun standInsSavedByOlderVersionsAreReplaced() = runBlocking {
        opened().read()
        forgetWhy()
        signIn()
        down += listOf("http", "others")
        assertEquals("别家的词", opened().read().first)
        down.clear()
        assertEquals("中文字幕", opened().read().first)

        // 平台自己的歌没有存错的可能，不用重新取
        val own = song("9")
        opened().read(own)
        forgetWhy()
        down += "http"
        assertEquals("别家的词", opened().read(own).first)
        // 没有存过的照旧报错，让界面说明原因
        assertFailsWith<NeriException> { opened().read(song("10")) }
        Unit
    }

    /** 上一个正式版存下的内容原样写进去要读得出来，新存的那一版也还能读 */
    @Test
    fun theReleasedVersionAndThisOneReadTheSameCache() = runBlocking {
        val own = song("9")
        opened().read(own)
        suspend fun payload() = device.context.database.use { queryOne("SELECT payload FROM lyrics_cache") { it.getText(0) } }!!
        assertEquals("别家的词", LenientJson.decodeFromString(Lyrics.serializer(), payload()).first)

        val released = """{"lines":[{"text":"旧的词","startMs":1000,"endMs":2000,"words":[{"text":"旧的","startMs":1000,"endMs":1500}],"translation":"old"}],"isSynced":true,"source":"NETEASE"}"""
        device.context.database.transaction { execute("UPDATE lyrics_cache SET payload = ?", released) }
        down += "http"
        val kept = opened().read(own)
        assertEquals("旧的词" to "old", kept.first to kept.lines.single().translation)
        assertTrue(kept.hasWordTiming && kept.isSynced)
        assertEquals(released, payload(), "没有动过，不用重写")
    }

    /** 确认没有字幕的视频，找到的那份就是定下来的 */
    @Test
    fun aVideoWithoutSubtitlesIsSettled() = runBlocking {
        signIn()
        tracks = ""
        assertEquals(LyricSource.NETEASE, opened().read().source)
        val asked = site.requests.size
        assertEquals(LyricSource.NETEASE, opened().read().source)
        assertEquals(asked, site.requests.size)
    }
}
