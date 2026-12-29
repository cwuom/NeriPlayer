@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.url.resolve

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.dlna.playback.DlnaPlaybackBridge
import moe.ouom.neriplayer.core.player.dlna.playback.DlnaPlaybackBridgePort
import moe.ouom.neriplayer.core.player.dlna.session.DlnaUrlResolution
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.lyrics.output.ExternalLyricOutputOwner
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.playback.BiliSponsorBlockPlaybackController
import moe.ouom.neriplayer.core.player.playback.BiliVideoSkipPlaybackController
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.prefetch.FakeGenericUrlPrefetchPort
import moe.ouom.neriplayer.core.player.prefetch.FakePrefetchCachePort
import moe.ouom.neriplayer.core.player.prefetch.FakeServerMediaPrefetchPort
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.prefetch.PlaybackDemandTracker
import moe.ouom.neriplayer.core.player.prefetch.PlayerCacheMediaPrefetcher
import moe.ouom.neriplayer.core.player.prefetch.ServerMediaPrefetcher
import moe.ouom.neriplayer.core.player.quality.TrafficAwarePlaybackQuality
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.report.AppPlatformPlayHistoryPort
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlRetryBudget
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.core.player.url.ListenTogetherStreams
import moe.ouom.neriplayer.core.player.url.PlaybackCacheDescriptors
import moe.ouom.neriplayer.core.player.url.PlaybackUrlEventsPort
import moe.ouom.neriplayer.core.player.url.ServerPlayback
import moe.ouom.neriplayer.core.player.url.StoragePermissionEvents
import moe.ouom.neriplayer.core.player.url.allowsCustomCacheKey
import moe.ouom.neriplayer.core.player.url.buildBiliPlaybackAudioInfo
import moe.ouom.neriplayer.core.player.url.buildBiliRepresentationIdentity
import moe.ouom.neriplayer.core.player.url.cache.CachedQualityRecheck
import moe.ouom.neriplayer.core.player.url.cache.PlaybackMediaItems
import moe.ouom.neriplayer.core.player.url.cache.PlaybackUrlCache
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.playback.BiliAudioStreamInfo
import moe.ouom.neriplayer.data.model.bilibili.skip.BiliSponsorBlockTarget
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.bilibili.video.VideoPage
import moe.ouom.neriplayer.data.model.bilibili.video.VideoStats
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.playback.BiliAudioDataSource
import moe.ouom.neriplayer.platform.bilibili.playback.BiliPlaybackRepository
import moe.ouom.neriplayer.platform.bilibili.skip.sponsorblock.BiliSponsorBlockRepository
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 真实的取流、缓存键、缓存库和读写，只把 B 站接口换成假的；每个分 P 的音频是一串不同的字节，放的是哪段一看便知 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BiliPartAudioCacheTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private lateinit var provider: StandaloneDatabaseProvider
    private lateinit var cache: SimpleCache
    private var online = true
    private var bitrateOf: (Long) -> Int = { 192 }
    private val downloaded = mutableListOf<Long>()

    @Before
    fun openCache() {
        provider = StandaloneDatabaseProvider(ApplicationProvider.getApplicationContext<Context>())
        cache = SimpleCache(temporary.newFolder("cache"), NoOpCacheEvictor(), provider)
    }

    @After
    fun closeCache() {
        cache.release()
        provider.close()
    }

    @Test
    fun `a complete copy of one part is not played for a song whose name selects another part`() = runTest {
        assertEquals(listOf(101L), play(WHOLE))

        assertEquals(listOf(102L), play(CHORUS))
        assertEquals(listOf(101L), play(WHOLE))
    }

    @Test
    fun `an old encoded id does not play the video that has the same number`() = runTest {
        assertEquals(listOf(101L), play(WHOLE))

        assertEquals(listOf(201L), play(WHOLE.copy(audioId = null)))
    }

    @Test
    fun `the rest of a partly cached part is not taken from another part`() = runTest {
        play(WHOLE, bytes = 4)

        assertEquals(listOf(102L), play(CHORUS))
    }

    @Test
    fun `an address prefetched for one part is not played for another`() = runTest {
        val resolver = resolver()
        val prefetch = prefetchOwner(FakeGenericUrlPrefetchPort(this).apply {
            playlist = listOf(WHOLE.copy(id = 1L, audioId = "1"), WHOLE)
            cacheKeyOf = mediaItems::computeCacheKey
            resolve = { resolver.resolveSongUrl(it, retryBudget = SongUrlRetryBudget(maxRetries = 0)) }
        })
        prefetch.prefetchNextTrack()
        while (prefetch.inFlightJob?.isActive == true) {
            runCurrent()
            Thread.sleep(1L)
        }

        assertEquals(listOf(102L), play(CHORUS, resolver(prefetch)))
        val prefetched = prefetch.consume(mediaItems.computeCacheKey(WHOLE), WHOLE) as? SongUrlResult.Success
        assertEquals("https://b.test/101", prefetched?.url)
    }

    @Test
    fun `a mod that renames the playing song neither changes the part nor downloads it again`() = runTest {
        play(CHORUS, bytes = 4)
        val shown = SongLabels.remember(CHORUS, CHORUS.copy(name = "Chorus (Live)", artist = "Band"))

        assertEquals("the rest comes from the same part", listOf(102L), play(shown))
        downloaded.clear()
        assertEquals(listOf(102L), play(shown))
        assertEquals(listOf(102L), play(CHORUS))
        assertEquals(emptyList<Long>(), downloaded)
    }

    @Test
    fun `a copy kept by an older version stays with the first song that plays it`() = runTest {
        keepOldCopy(part = 101L)

        assertEquals(listOf(101L), play(WHOLE))
        assertEquals(emptyList<Long>(), downloaded)
        assertEquals(listOf(102L), play(CHORUS))
        assertEquals(listOf(101L), play(WHOLE))
        assertEquals(listOf(102L), downloaded)

        online = false
        assertEquals("offline a song does not get another part either", emptyList<Long>(), play(CHORUS.copy(name = "Ending")))
        assertEquals(listOf(101L), play(WHOLE))
    }

    @Test
    fun `looking up an older copy without playing it does not claim it`() = runTest {
        keepOldCopy(part = 101L)

        assertEquals("http://offline.cache/bili-$VIDEO-high", (resolver().resolveSongUrl(CHORUS) as SongUrlResult.Success).url)

        assertEquals(listOf(101L), play(WHOLE))
        assertEquals(emptyList<Long>(), downloaded)
    }

    @Test
    fun `an older copy plays offline and while a mod chooses the quality`() = runTest {
        keepOldCopy(part = 101L)
        `when`(quality.isChosenByMod(PlaybackAudioSource.BILIBILI)).thenReturn(true)
        assertEquals(listOf(101L), play(WHOLE))

        online = false
        assertEquals(listOf(101L), play(WHOLE))
        assertEquals(emptyList<Long>(), downloaded)
    }

    @Test
    fun `an older copy in another chosen quality is found too`() = runTest {
        `when`(quality.otherPlayableQualities(PlaybackAudioSource.BILIBILI, "high", false)).thenReturn(listOf("hires"))
        keepOldCopy(part = 101L, quality = "hires")

        assertEquals(listOf(101L), play(WHOLE))
        assertEquals(emptyList<Long>(), downloaded)
        assertEquals(listOf(102L), play(CHORUS))
    }

    @Test
    fun `casting an older copy keeps it for that song`() = runTest {
        keepOldCopy(part = 101L)
        val offline = resolver().resolveSongUrl(WHOLE)

        val cast = castBridge(offline).resolveSongUrlForDlna(WHOLE, forPrequeue = false) as DlnaUrlResolution.Success

        assertEquals(List(AUDIO_BYTES) { 0.toByte() }, File(cast.result.url).readBytes().toList())
        assertEquals(listOf(102L), play(CHORUS))
    }

    @Test
    fun `casting does not use an older copy that another song took after the lookup`() = runTest {
        keepOldCopy(part = 101L)
        val offline = resolver().resolveSongUrl(CHORUS)
        assertEquals(listOf(101L), play(WHOLE))

        val cast = castBridge(offline, refreshed = resolver().resolveSongUrl(CHORUS))
            .resolveSongUrlForDlna(CHORUS, forPrequeue = false) as DlnaUrlResolution.Success

        assertEquals("https://b.test/102", cast.result.url)
    }

    @Test
    fun `resolving the next part does not replace the segments to skip in the playing one`() = runTest {
        BiliVideoSkipPlaybackController.onPlaybackRequestStarted(WHOLE, attempt.requestToken)
        nowPlaying.publishCurrentSong(WHOLE)

        resolver().resolveSongUrl(WHOLE)
        resolver().resolveSongUrl(CHORUS)

        assertEquals(101L, BiliVideoSkipPlaybackController.activeTargetFor(WHOLE)?.cid)
    }

    @Test
    fun `history and skipped segments follow the part that plays although a mod renamed the song`() = runTest {
        val shown = SongLabels.remember(CHORUS, CHORUS.copy(name = "Chorus (Remix)", artist = "Band"))
        val settings = mock(SettingsRepository::class.java)
        `when`(settings.settingFlow(AutoSettingsSchema.playback.biliSponsorBlockEnabled)).thenReturn(MutableStateFlow(true))
        val segments = mock(BiliSponsorBlockRepository::class.java, Answer<Any?> { emptyList<Any>() })
        val repositories = mock(PlayerRepositoryDependencies::class.java)
        `when`(repositories.settingsRepo).thenReturn(settings)
        `when`(repositories.biliSponsorBlockRepository).thenReturn(segments)
        `when`(repositories.biliClient).thenReturn(client)
        PlayerTestEnvironment.install(repositories = repositories)
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + Job())
        try {
            BiliVideoSkipPlaybackController.onPlaybackRequestStarted(shown, 1L)
            BiliVideoSkipPlaybackController.prepareActiveBiliTrackTarget(shown, 1L, scope)
            BiliSponsorBlockPlaybackController.prepareActiveBiliTrackTarget(shown, 1L, scope)

            assertEquals(102L, BiliVideoSkipPlaybackController.activeTargetFor(shown)?.cid)
            val requested = mockingDetails(segments).invocations.single { it.method.name == "loadAutoSkipSegments" }
            assertEquals(102L, (requested.arguments.first() as BiliSponsorBlockTarget).cid)
            val history = AppPlatformPlayHistoryPort({ mock(NeteaseClient::class.java) }, { client }, { "" }, { null })
            assertEquals(102L, history.resolveBiliTarget(shown)?.cid)
        } finally {
            scope.cancel()
            BiliSponsorBlockPlaybackController.onPlaybackRequestStarted(shown, -1L)
            PlayerTestEnvironment.reset()
        }
    }

    /** 以前的版本存下的整首缓存，键里只有视频号 */
    private suspend fun keepOldCopy(part: Long, quality: String = "high") {
        val key = "bili-$VIDEO-$quality"
        val stream = streams.fetchAudioStreams("BV$VIDEO", part).single()
        descriptors.synchronizeCachedPlaybackDescriptor(
            cacheKey = key,
            audioInfo = buildBiliPlaybackAudioInfo(stream, listOf(stream)) { "" },
            expectedContentLength = null,
            representationIdentity = buildBiliRepresentationIdentity(stream),
            ownerSong = WHOLE
        )
        read(stream.url, key, AUDIO_BYTES)
        downloaded.clear()
    }

    /** 像播放器那样取流、核对缓存再读音频，返回听到的是哪几个分 P */
    private suspend fun play(song: SongItem, resolver: SongUrlResolver = resolver(), bytes: Int = AUDIO_BYTES): List<Long> {
        val result = resolver.resolveSongUrl(song) as? SongUrlResult.Success ?: return emptyList()
        val key = result.cacheKeyOverride ?: mediaItems.computeCacheKey(song)
        val synchronized = descriptors.synchronizeCachedPlaybackDescriptor(
            cacheKey = key,
            audioInfo = result.audioInfo,
            expectedContentLength = result.expectedContentLength,
            representationIdentity = result.representationIdentity,
            ownerSong = song
        )
        check(synchronized.allowsCustomCacheKey()) { "cache is unusable: $synchronized" }
        return read(result.url, key, bytes).map { FIRST_PART + it }.distinct()
    }

    private fun read(url: String, key: String, bytes: Int): List<Byte> {
        val source = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory { ByteArrayDataSource(::download) }
            .createDataSource()
        source.open(DataSpec.Builder().setUri(url).setKey(key).build())
        val heard = ByteArray(bytes)
        var size = 0
        try {
            while (size < bytes) {
                val count = source.read(heard, size, bytes - size)
                if (count == C.RESULT_END_OF_INPUT) break
                size += count
            }
        } finally {
            source.close()
        }
        return heard.take(size)
    }

    private fun download(uri: Uri): ByteArray {
        val cid = uri.lastPathSegment?.toLongOrNull()?.takeIf { online } ?: throw IOException("not reachable: $uri")
        downloaded += cid
        return ByteArray(AUDIO_BYTES) { (cid - FIRST_PART).toByte() }
    }

    private val client: BiliClient = mock(BiliClient::class.java, Answer<Any?> { call ->
        if (call.method.name != "getVideoBasicInfoByAvid") return@Answer RETURNS_DEFAULTS.answer(call)
        if (!online) throw IOException("offline")
        videos[call.getArgument<Long>(0)] ?: throw IOException("no such video")
    })
    private val streams = object : BiliAudioDataSource {
        override val client = this@BiliPartAudioCacheTest.client

        override suspend fun fetchAudioStreams(bvid: String, cid: Long): List<BiliAudioStreamInfo> {
            val url = "https://b.test/$cid"
            return listOf(BiliAudioStreamInfo(30280, "audio/mp4", bitrateOf(cid), null, url, listOf(url)))
        }
    }
    private val application = mock(Application::class.java).also { app ->
        val connectivity = mock(ConnectivityManager::class.java)
        val network = mock(Network::class.java)
        val connected = mock(NetworkCapabilities::class.java, Answer<Any?> { it.method.returnType == Boolean::class.java })
        `when`(connectivity.activeNetwork).thenAnswer { network.takeIf { online } }
        `when`(connectivity.getNetworkCapabilities(network)).thenReturn(connected)
        `when`(app.getSystemService(ConnectivityManager::class.java)).thenReturn(connectivity)
        `when`(app.cacheDir).thenAnswer { temporary.root }
    }
    private val engine = mock(PlayerEngineHandles::class.java, Answer<Any?> { call ->
        when (call.method.name) {
            "getApplication" -> application
            "getCache", "awaitPlaybackMediaCache" -> cache
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })
    // 已取消，跳过片段的设置和下载都不会真的开始
    private val runtimeSession = mock(PlayerRuntimeSession::class.java).also {
        `when`(it.ioScope).thenReturn(CoroutineScope(Job().apply { cancel() }))
    }
    private val quality = mock(TrafficAwarePlaybackQuality::class.java).also {
        `when`(it.effectiveBiliQuality()).thenReturn("high")
    }
    private val gate = mock(ListenTogetherPlaybackGate::class.java)
    private val attempt = PlaybackAttemptOwner(Any()) { 0L }
    private val currentMedia = CurrentPlaybackMediaOwner()
    private val nowPlaying = NowPlayingStateOwner()
    private val events = object : PlaybackUrlEventsPort {
        override fun getLocalizedString(resId: Int, vararg args: Any): String = "res-$resId"
        override fun postPlayerEvent(event: PlayerEvent) = Unit
    }
    private val descriptors = PlaybackCacheDescriptors(engine)
    private val mediaItems = PlaybackMediaItems(engine, PlayerPreferencesOwner(), quality, descriptors)
    private val urlCache = PlaybackUrlCache(engine, descriptors, mediaItems, currentMedia, nowPlaying, attempt, events)
    private val mods = ModPlaybackUrls({ null }, { "high" }, { true }, events, { 0L })

    private fun resolver(prefetch: GenericUrlPrefetchOwner = mock(GenericUrlPrefetchOwner::class.java)) = SongUrlResolver(
        engine = engine,
        currentMedia = currentMedia,
        playbackAttempt = attempt,
        listenTogetherGate = gate,
        listenTogetherStreams = mock(ListenTogetherStreams::class.java),
        playbackMediaItems = mediaItems,
        completeCache = CompletePlaybackCache(engine, mediaItems, urlCache, mock(CachedQualityRecheck::class.java)),
        localPlayback = mock(LocalPlaybackUrls::class.java),
        genericUrlPrefetch = prefetch,
        storagePermissionEvents = mock(StoragePermissionEvents::class.java),
        serverPlayback = mock(ServerPlayback::class.java),
        netease = mock(NeteasePlaybackUrls::class.java),
        bili = BiliPlaybackUrls(
            engine, runtimeSession, { client }, { BiliPlaybackRepository(streams) { "high" } },
            quality, nowPlaying, attempt, gate, events
        ),
        youtube = mock(YouTubePlaybackUrls::class.java),
        mods = mods
    )

    private fun castBridge(resolved: SongUrlResult, refreshed: SongUrlResult = resolved) = DlnaPlaybackBridge(
        engine, runtimeSession, nowPlaying, mock(PlayerQueueStateStore::class.java), mock(PlaybackStatusOwner::class.java),
        mock(PlaybackResumeOwner::class.java), attempt, currentMedia, PlayerPreferencesOwner(), mock(PlaybackProgressOwner::class.java),
        mock(ExternalLyricOutputOwner::class.java), mock(PlayerStatePersistence::class.java), { false },
        mock(DlnaPlaybackBridgePort::class.java, Answer<Any?> { call ->
            when {
                call.method.name != "resolveSongUrl" -> RETURNS_DEFAULTS.answer(call)
                call.getArgument<Boolean>(1) -> refreshed
                else -> resolved
            }
        })
    )

    private fun TestScope.prefetchOwner(port: FakeGenericUrlPrefetchPort): GenericUrlPrefetchOwner {
        val cachePort = FakePrefetchCachePort()
        val demand = PlaybackDemandTracker()
        return GenericUrlPrefetchOwner(
            port = port,
            cachePort = cachePort,
            media = PlayerCacheMediaPrefetcher(cachePort, demand),
            serverPrefetch = ServerMediaPrefetcher(FakeServerMediaPrefetchPort(), cachePort, demand),
            demand = demand,
            clock = { testScheduler.currentTime }
        )
    }

    private companion object {
        const val VIDEO = 170001L
        const val FIRST_PART = 101L
        const val AUDIO_BYTES = 16

        val WHOLE = SongItem(
            id = VIDEO,
            name = "Whole concert",
            artist = "UP",
            album = "Bilibili",
            albumId = 0L,
            durationMs = 600_000L,
            coverUrl = null,
            channelId = "bilibili",
            audioId = VIDEO.toString()
        )
        val CHORUS = WHOLE.copy(name = "Chorus")

        val videos = mapOf(
            VIDEO to video(VIDEO, "Whole concert", listOf(101L to "Opening", 102L to "Chorus", 103L to "Ending")),
            // 旧版把 av17 的第 1 P 存成 170001
            17L to video(17L, "Older video", listOf(201L to "Whole concert"))
        )

        fun video(avid: Long, title: String, parts: List<Pair<Long, String>>) = VideoBasicInfo(
            aid = avid,
            bvid = "BV$avid",
            title = title,
            coverUrl = "",
            desc = "",
            durationSec = 600,
            ownerMid = 1L,
            ownerName = "UP",
            ownerFace = "",
            stats = VideoStats(0L, 0L, 0L, 0L, 0L, 0L, 0L),
            pages = parts.mapIndexed { index, (cid, part) ->
                VideoPage(cid = cid, page = index + 1, part = part, durationSec = 200, width = 0, height = 0)
            }
        )
    }
}
