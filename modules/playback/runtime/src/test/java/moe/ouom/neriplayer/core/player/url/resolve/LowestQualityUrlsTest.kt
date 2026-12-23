package moe.ouom.neriplayer.core.player.url.resolve

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.quality.TrafficAwarePlaybackQuality
import moe.ouom.neriplayer.core.player.resolver.netease.NeteaseFallbackResolver
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.url.ListenTogetherStreams
import moe.ouom.neriplayer.core.player.url.PlaybackUrlEventsPort
import moe.ouom.neriplayer.core.player.url.ServerPlayback
import moe.ouom.neriplayer.core.player.url.StoragePermissionEvents
import moe.ouom.neriplayer.core.player.url.cache.PlaybackMediaItems
import moe.ouom.neriplayer.core.player.url.cache.PlaybackUrlCache
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.playback.BiliAudioStreamInfo
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.playback.BiliAudioDataSource
import moe.ouom.neriplayer.platform.bilibili.playback.BiliPlaybackRepository
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.youtube.repository.YouTubeMusicPlaybackRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.stubbing.Answer

/** 走真实的各平台取流代码，只把平台接口换成脚本应答 */
class LowestQualityUrlsTest {
    private val requested = ArrayList<String>()
    private var neteaseAnswer = FULL
    private var biliStreams = listOf(
        stream("https://b.test/192", 192), stream("https://b.test/64", 64), stream("https://b.test/132", 132),
        stream("https://b.test/hires", 32, tag = "hires")
    )
    private val neteaseClient = mock(NeteaseClient::class.java, Answer<Any?> { call ->
        if (call.method.name != "getSongDownloadUrl") return@Answer RETURNS_DEFAULTS.answer(call)
        requested += "netease ${call.arguments[0]} ${call.arguments[1]}"
        neteaseAnswer
    })
    private val biliSource = object : BiliAudioDataSource {
        override val client = mock(BiliClient::class.java)

        override suspend fun fetchAudioStreams(bvid: String, cid: Long): List<BiliAudioStreamInfo> {
            requested += "bili $bvid $cid"
            return biliStreams
        }
    }
    private val youtubeRepository = mock(YouTubeMusicPlaybackRepository::class.java, Answer<Any?> { call ->
        if (call.method.name.startsWith("getBestPlayableAudio")) requested += "youtube ${call.arguments.take(5)}"
        null
    })
    private val events = mock(PlaybackUrlEventsPort::class.java)

    @Test
    fun `a netease song is asked for in its lowest quality only`() = runTest {
        assertEquals(listOf("https://n.test/a.mp3"), resolver().lowestQualityUrls(NETEASE, "netease-1-lossless-fallback-v1"))
        assertEquals(listOf("netease 1 standard"), requested)
    }

    @Test
    fun `a preview or a refusal gives no address and shows no error`() = runTest {
        neteaseAnswer = PREVIEW
        assertTrue(resolver().lowestQualityUrls(NETEASE, "netease-1-exhigh").isEmpty())
        neteaseAnswer = NO_COPYRIGHT
        assertTrue(resolver().lowestQualityUrls(NETEASE, "netease-1-exhigh").isEmpty())

        verifyNoInteractions(events)
    }

    @Test
    fun `a netease song replaced by a video is taken from the same video`() = runTest {
        val urls = resolver().lowestQualityUrls(NETEASE, "bili-auto-BV1UyuRz5ERv-31144021363-id-30280")

        assertEquals(listOf("https://b.test/64", "https://b.test/64-backup"), urls)
        assertEquals(listOf("bili BV1UyuRz5ERv 31144021363"), requested)
    }

    @Test
    fun `audio that may be another recording is never fetched`() = runTest {
        val keys = listOf("netease-2-exhigh", "listen-together-stream-1-2", "subsonic:v1:p:s:raw:v1", "ytmusic-video-low", "")

        assertTrue(keys.all { resolver().lowestQualityUrls(NETEASE, it).isEmpty() })
        assertTrue(requested.isEmpty())
    }

    @Test
    fun `youtube is asked for a single low quality file without touching the running playback`() = runTest {
        assertTrue(resolver().lowestQualityUrls(YOUTUBE, "ytmusic-video-high-stable-m4a").isEmpty())

        // 依次是视频、音质、强制刷新、必须是直链、优先 M4A
        assertEquals(listOf("youtube [video, low, false, true, false]"), requested)
        verifyNoInteractions(events)
    }

    @Test
    fun `a bilibili song that cannot be found gives no address`() = runTest {
        assertTrue(resolver().lowestQualityUrls(BILI, "bili-aid-cid-high").isEmpty())
        assertTrue(requested.isEmpty())
    }

    @Test
    fun `a song that is not playing is taken from its own platform and nowhere else`() = runTest {
        assertEquals(listOf("https://n.test/a.mp3"), resolver().lowestQualityUrls(NETEASE.copy(channelId = ListenTogetherChannels.NETEASE)))
        requested.clear()

        assertTrue(resolver().lowestQualityUrls(SongItem(5L, "local", "a", "__local_files__", 0L, 1L, null)).isEmpty())
        assertTrue(requested.isEmpty())

        resolver().lowestQualityUrls(YOUTUBE.copy(channelId = null, album = "", neteaseArtists = null))
        assertEquals("older songs are known by their address", 1, requested.size)
    }

    @Test
    fun `only ordinary streams with an address count as low quality`() {
        assertNull(lowestBitrateStream(listOf(stream("", 64), stream("https://b.test/dolby", 48, tag = "dolby"))))
        val unknown = stream("https://b.test/unknown", 0)
        assertEquals(132, lowestBitrateStream(listOf(unknown, stream("https://b.test/132", 132)))?.bitrateKbps)
        assertEquals(unknown, lowestBitrateStream(listOf(unknown)))
    }

    private fun resolver(): SongUrlResolver {
        val engine = mock(PlayerEngineHandles::class.java)
        val quality = mock(TrafficAwarePlaybackQuality::class.java)
        val gate = mock(ListenTogetherPlaybackGate::class.java)
        val attempt = PlaybackAttemptOwner(Any()) { 0L }
        return SongUrlResolver(
            engine = engine,
            currentMedia = CurrentPlaybackMediaOwner(),
            playbackAttempt = attempt,
            listenTogetherGate = gate,
            listenTogetherStreams = mock(ListenTogetherStreams::class.java),
            playbackMediaItems = mock(PlaybackMediaItems::class.java),
            playbackUrlCache = mock(PlaybackUrlCache::class.java),
            localPlayback = mock(LocalPlaybackUrls::class.java),
            genericUrlPrefetch = mock(GenericUrlPrefetchOwner::class.java),
            storagePermissionEvents = mock(StoragePermissionEvents::class.java),
            serverPlayback = mock(ServerPlayback::class.java),
            netease = NeteasePlaybackUrls(
                engine, { neteaseClient }, quality, mock(NeteaseFallbackResolver::class.java),
                mock(ListenTogetherStreams::class.java), events, mock(ModPlaybackUrls::class.java)
            ),
            bili = BiliPlaybackUrls(
                engine, mock(PlayerRuntimeSession::class.java), { biliSource.client },
                { BiliPlaybackRepository(biliSource) { "high" } }, quality, mock(NowPlayingStateOwner::class.java), attempt, gate, events
            ),
            youtube = YouTubePlaybackUrls(
                engine, { youtubeRepository }, quality, mock(PlaybackProgressOwner::class.java), events
            ),
            mods = mock(ModPlaybackUrls::class.java)
        )
    }

    private companion object {
        const val FULL = """{"code":200,"data":[{"id":1,"url":"http://n.test/a.mp3","code":200,"time":180000}]}"""
        const val PREVIEW =
            """{"code":200,"data":[{"id":1,"url":"http://n.test/a.mp3","code":200,"freeTrialInfo":{"start":0,"end":30}}]}"""
        const val NO_COPYRIGHT = """{"code":200,"data":[{"id":1,"url":null,"code":404}]}"""
        val NETEASE = SongItem(1L, "song", "artist", "album", 1L, 180_000L, null)
        val YOUTUBE = NETEASE.copy(
            channelId = ListenTogetherChannels.YOUTUBE_MUSIC, audioId = "video",
            mediaUri = "https://music.youtube.com/watch?v=video"
        )
        val BILI = NETEASE.copy(channelId = ListenTogetherChannels.BILIBILI, audioId = "aid", subAudioId = "cid")

        fun stream(url: String, kbps: Int, tag: String? = null) =
            BiliAudioStreamInfo(null, "audio/mp4", kbps, tag, url, listOf(url, "$url-backup"))
    }
}
