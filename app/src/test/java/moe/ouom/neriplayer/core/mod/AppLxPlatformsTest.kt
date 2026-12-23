package moe.ouom.neriplayer.core.mod

import java.io.IOException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.music.QQMusicSongKeys
import moe.ouom.neriplayer.data.model.music.SongDetails
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import moe.ouom.neriplayer.mod.audio.LxPlatform
import moe.ouom.neriplayer.mod.audio.LxSongId
import moe.ouom.neriplayer.mod.audio.LxSongRef
import moe.ouom.neriplayer.platform.lyrics.api.client.KugouLyricsClient
import moe.ouom.neriplayer.platform.lyrics.repository.KugouLyricsRepository
import moe.ouom.neriplayer.platform.lyrics.search.SearchManager
import moe.ouom.neriplayer.platform.search.api.SearchApi
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class AppLxPlatformsTest {
    private val song = SongItem(1, "晴天", "周杰伦", "叶惠美", 0, 269_000, null)
    private val asked = mutableListOf<MusicPlatform>()
    private val kugouPages = mutableListOf<String?>()
    private var lyric: String? = "[00:00.00]故事的小黄花"
    private var netease = """{"code":200,"result":{"songs":[{"id":186016,"name":"晴天","ar":[{"id":1,"name":"周杰伦"}],"al":{"id":2,"name":"叶惠美"},"dt":269000}]}}"""
    private val offsets = mutableListOf<Int>()

    private fun api(platform: MusicPlatform) = object : SearchApi {
        override suspend fun search(keyword: String, page: Int): List<SongSearchInfo> {
            asked += platform
            return listOf(
                SongSearchInfo("cover", "晴天 (翻唱)", "别人/群星", "4:29", platform, null, null),
                SongSearchInfo("mid", "晴天", "周杰伦", "4:29", platform, "叶惠美", "https://y.qq.com/a.jpg", QQMusicSongKeys(97773, "file", "album"))
            )
        }

        override suspend fun getSongInfo(id: String) = SongDetails(id, "晴天", "周杰伦", "叶惠美", null, lyric, " ")
    }

    private val kugou = KugouLyricsRepository(KugouLyricsClient(OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url
        kugouPages += url.queryParameter("page")
        val body = if (url.host != "mobilecdn.kugou.com") "{}" else """
            {"data":{"info":[
              {"hash":"LIVE","album_audio_id":1,"songname":"晴天","singername":"周杰伦、群星","duration":330},
              {"hash":"HASH","320hash":"HIGH","sqhash":"BEST","album_audio_id":2,"audio_id":3,"album_id":"4","songname":"晴天",
               "singername":"周杰伦","album_name":"叶惠美","duration":269,"trans_param":{"union_cover":"http://imge.kugou.com/{size}.jpg"}}
            ]}}
        """
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body.toResponseBody()).build()
    }.build()))
    private val platforms = AppLxPlatforms({ SearchManager(::api) }, { api(MusicPlatform.QQ_MUSIC) }, { kugou }) { _, offset, _ ->
        offsets += offset
        netease
    }
    private val qqId = LxSongId("mid", "album", songId = "97773", mediaMid = "file", albumMid = "album")
    private val kugouId = LxSongId("3", "4", hash = "HASH", hashes = mapOf("320k" to "HIGH", "flac" to "BEST"), albumAudioId = "2")

    @Test
    fun onlyTheSameRecordingIsAccepted() = runBlocking {
        assertEquals(qqId, platforms.find(LxPlatform.QQMusic, song))
        assertEquals("only the asked platform is searched", setOf(MusicPlatform.QQ_MUSIC), asked.toSet())
        assertEquals("mid", platforms.find(LxPlatform.NetEase, song)?.songmid)
        assertEquals(kugouId, platforms.find(LxPlatform.Kugou, song))
        assertNull(platforms.find(LxPlatform.Kugou, song.copy(durationMs = 100_000)))
        assertNull(platforms.find(LxPlatform.QQMusic, song.copy(artist = "林俊杰")))
    }

    @Test
    fun searchResultsCarryEverythingAScriptNeeds() = runBlocking {
        val (cover, qq) = platforms.search(LxPlatform.QQMusic, "晴天", 1)
        assertEquals("别人 / 群星", cover.artist)
        assertEquals(LxSongRef(LxPlatform.QQMusic, qqId), LxSongRef.from(qq))
        assertEquals(listOf("晴天", "周杰伦", "叶惠美", "https://y.qq.com/a.jpg"), listOf(qq.name, qq.artist, qq.album, qq.coverUrl))
        assertEquals(269_000L, qq.durationMs)

        val (live, fromKugou) = platforms.search(LxPlatform.Kugou, "晴天", 3)
        assertEquals("周杰伦 / 群星", live.artist)
        assertEquals("3", kugouPages.last())
        assertEquals(LxSongRef(LxPlatform.Kugou, kugouId), LxSongRef.from(fromKugou))
        assertEquals("https://imge.kugou.com/480.jpg", fromKugou.coverUrl)

        val fromNetease = platforms.search(LxPlatform.NetEase, "晴天", 2).single()
        assertEquals("an ordinary NetEase song", "netease" to "186016", fromNetease.channelId to fromNetease.audioId)
        assertEquals(listOf(30), offsets)
        netease = "<html>"
        assertThrows(IOException::class.java) { runBlocking { platforms.search(LxPlatform.NetEase, "晴天", 1) } }
        assertEquals(3_723_000L, lxDurationMillis("1:02:03"))
        assertEquals(0L, lxDurationMillis("?"))
    }

    @Test
    fun lyricsComeFromThePlatformTheSongWasFoundOn() = runBlocking {
        val found = platforms.lyrics(LxPlatform.QQMusic, qqId, song)
        assertEquals("[00:00.00]故事的小黄花" to null, found?.lyric to found?.translated)
        lyric = ""
        assertNull(platforms.lyrics(LxPlatform.QQMusic, qqId, song))
        assertNull(platforms.lyrics(LxPlatform.Kugou, kugouId, song))
        assertNull(platforms.lyrics(LxPlatform.NetEase, LxSongId("1"), song))
    }
}
