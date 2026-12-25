package moe.ouom.neriplayer.core.player.resolver.netease

import java.io.IOException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.playback.BiliAudioStreamInfo
import moe.ouom.neriplayer.data.model.bilibili.search.SearchVideoItem
import moe.ouom.neriplayer.data.model.bilibili.search.SearchVideoPage
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.bilibili.video.VideoPage
import moe.ouom.neriplayer.data.model.bilibili.video.VideoStats
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.playback.BiliPlaybackRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer

class NeteaseBiliSourceFinderTest {
    private val song = SongItem(1, "Quiet Harbor", "Mira Vale", "Tides", 0, 200_000, null)
    private val stream = BiliAudioStreamInfo(30280, "audio/mp4", 192, null, "https://a/1.m4s", listOf("https://a/1.m4s", "https://b/1.m4s"))
    private var results = listOf(item("BV1", "Mira Vale - Quiet Harbor"))
    private val searched = mutableListOf<Int>()
    private val qualities = mutableListOf<String?>()
    private var search: (Int) -> List<SearchVideoItem> = { results }

    private val client = mock(BiliClient::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "searchVideos" -> {
                val duration = call.getArgument<Int>(3).also(searched::add)
                SearchVideoPage(1, 20, 1, 1, search(duration))
            }
            "getVideoBasicInfoByBvid" -> info(call.getArgument(0))
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })
    private val repo = mock(BiliPlaybackRepository::class.java, Answer<Any?> { call ->
        if (call.method.name != "getAudioWithDecision") return@Answer RETURNS_DEFAULTS.answer(call)
        qualities += call.getArgument<String?>(2)
        listOf(stream) to stream
    })
    private val finder = NeteaseBiliSourceFinder({ client }, { repo }) { "label" }

    private fun item(bvid: String, title: String) = SearchVideoItem(1, bvid, title, title, "Mira Vale", 1, "", 200, null, null)

    private fun info(bvid: String) = VideoBasicInfo(
        aid = 1, bvid = bvid, title = "Mira Vale - Quiet Harbor", coverUrl = "", desc = "", durationSec = 200, ownerMid = 1,
        ownerName = "Mira Vale", ownerFace = "", stats = VideoStats(0, 0, 0, 0, 0, 0, 0), pages = listOf(VideoPage(7, 1, "Quiet Harbor", 200, 0, 0))
    )

    private fun find(quality: String? = null) = runBlocking { finder.find(song, deferAlternates = true, biliQuality = quality) }

    @Test
    fun `playback and downloads find the same video, each in its own quality`() {
        val played = checkNotNull(find())
        val saved = checkNotNull(find("low"))
        assertEquals("https://a/1.m4s", played.url)
        assertEquals(200_000L, played.durationMs)
        assertEquals(played.url, saved.url)
        assertEquals("BV1" to 7L, neteaseAutoBiliIdsOrNull(saved.cacheKeyOverride.orEmpty())?.let { it.bvid to it.cid })
        assertEquals(listOf(null, "low"), qualities)
    }

    @Test
    fun `an empty or failed search is repeated without the length filter`() {
        search = { duration -> if (duration == 0) results else emptyList() }
        assertEquals("https://a/1.m4s", find()?.url)
        assertEquals(0, searched.last())
        search = { duration -> if (duration == 0) results else throw IOException("412") }
        assertEquals("https://a/1.m4s", find()?.url)
    }

    @Test
    fun `nothing is returned when the site has no match`() {
        search = { emptyList() }
        assertNull(find())
        assertNull(runBlocking { finder.find(song.copy(name = "", artist = "")) })
        assertEquals(emptyList<String?>(), qualities)
    }
}
