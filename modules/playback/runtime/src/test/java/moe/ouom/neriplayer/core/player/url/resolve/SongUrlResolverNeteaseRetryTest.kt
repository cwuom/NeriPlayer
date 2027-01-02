package moe.ouom.neriplayer.core.player.url.resolve

import android.app.Application
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.prefetch.FakeGenericUrlPrefetchPort
import moe.ouom.neriplayer.core.player.prefetch.FakePrefetchCachePort
import moe.ouom.neriplayer.core.player.prefetch.FakeServerMediaPrefetchPort
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.prefetch.PlaybackDemandTracker
import moe.ouom.neriplayer.core.player.prefetch.PlayerCacheMediaPrefetcher
import moe.ouom.neriplayer.core.player.prefetch.ServerMediaPrefetcher
import moe.ouom.neriplayer.core.player.quality.TrafficAwarePlaybackQuality
import moe.ouom.neriplayer.core.player.resolver.netease.NeteaseFallbackResolver
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.core.player.runtime.source.SONG_URL_RESOLUTION_RETRY_COUNT
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlFailureKind
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlRetryBudget
import moe.ouom.neriplayer.core.player.url.ListenTogetherStreams
import moe.ouom.neriplayer.core.player.url.PlaybackUrlEventsPort
import moe.ouom.neriplayer.core.player.url.ServerPlayback
import moe.ouom.neriplayer.core.player.url.StoragePermissionEvents
import moe.ouom.neriplayer.core.player.url.cache.CachedQualityRecheck
import moe.ouom.neriplayer.core.player.url.cache.PlaybackMediaItems
import moe.ouom.neriplayer.core.player.url.cache.PlaybackUrlCache
import moe.ouom.neriplayer.core.player.url.neteaseFailureKind
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModFailure
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.extension.ModStream
import moe.ouom.neriplayer.data.model.extension.ModUnavailableException
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.api.playback.parser.NeteasePlaybackResponseParser.FailureReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer

/** 走真实的 SongUrlResolver 和 NeteasePlaybackUrls，网易云接口用脚本应答代替 */
@OptIn(ExperimentalCoroutinesApi::class)
class SongUrlResolverNeteaseRetryTest {
    private val requestedLevels = mutableListOf<String>()
    private var respond: (String) -> String = { NO_COPYRIGHT }
    private val client: NeteaseClient = mock(NeteaseClient::class.java, Answer<Any?> { invocation ->
        if (invocation.method.name == "getSongDownloadUrl") {
            requestedLevels += invocation.getArgument<String>(1)
            respond(invocation.getArgument(1))
        } else {
            RETURNS_DEFAULTS.answer(invocation)
        }
    })
    private val shownErrors = mutableListOf<String>()
    private val events = object : PlaybackUrlEventsPort {
        override fun getLocalizedString(resId: Int, vararg args: Any): String = "res-$resId"

        override fun postPlayerEvent(event: PlayerEvent) {
            if (event is PlayerEvent.ShowError) shownErrors += event.message
        }
    }
    private val engine = mock(PlayerEngineHandles::class.java).also {
        `when`(it.application).thenReturn(mock(Application::class.java))
    }
    private val quality = mock(TrafficAwarePlaybackQuality::class.java).also {
        `when`(it.effectiveNeteaseQuality()).thenReturn("exhigh")
    }
    private val listenTogetherGate = mock(ListenTogetherPlaybackGate::class.java)
    private val listenTogetherStreams = mock(ListenTogetherStreams::class.java)
    private var autoBiliEnabled = false
    private val autoBiliAnswers = ArrayDeque<SongUrlResult.Success?>()
    private var autoBiliSearches = 0
    private val fallback: NeteaseFallbackResolver = mock(NeteaseFallbackResolver::class.java, Answer<Any?> { invocation ->
        when (invocation.method.name) {
            "isAutoBiliSourceEnabled" -> autoBiliEnabled
            "tryResolveNeteaseAutoBiliSource" -> {
                autoBiliSearches++
                autoBiliAnswers.removeFirstOrNull()
            }
            else -> RETURNS_DEFAULTS.answer(invocation)
        }
    })
    /** 整首缓存好的低音质，平台已经说过有更好的 */
    private var cachedCopy: SongUrlResult.Success? = null
    private val urlCache = mock(PlaybackUrlCache::class.java, Answer<Any?> { invocation ->
        if (invocation.method.name.startsWith("tryReadVerified")) cachedCopy else RETURNS_DEFAULTS.answer(invocation)
    })
    private val recheck = mock(CachedQualityRecheck::class.java).also {
        `when`(it.hasBetterQualityOnline(CACHE_KEY)).thenReturn(true)
    }
    private val modAudio = FakeModAudio()
    private val mods = ModPlaybackUrls({ modAudio }, { "exhigh" }, { true }, events, { 0L })
    private var biliAttempts = 0
    private var respondBili: () -> SongUrlResult = { SongUrlResult.Failure }
    private val bili = mock(BiliPlaybackUrls::class.java, Answer<Any?> { invocation ->
        if (!invocation.method.name.startsWith("getBiliAudioUrl")) return@Answer RETURNS_DEFAULTS.answer(invocation)
        biliAttempts++
        respondBili().also { result ->
            val sideEffects = invocation.arguments.filterIsInstance<RefreshResolverSideEffects>().single()
            if (result is SongUrlResult.Failure && false in invocation.arguments) sideEffects.emitError { shownErrors += "bili" }
        }
    })
    private val netease = NeteasePlaybackUrls(
        engine = engine,
        neteaseClient = { client },
        trafficAwarePlaybackQuality = quality,
        neteaseFallbackResolver = fallback,
        listenTogetherStreams = listenTogetherStreams,
        events = events,
        mods = mods
    )

    @Test
    fun `a song without copyright walks the quality cascade once and skips the backoff`() = runTest {
        val result = resolver().resolveSongUrl(SONG)

        assertSame(SongUrlResult.Failure, result)
        assertEquals(listOf("exhigh", "higher", "standard"), requestedLevels)
        assertEquals(0L, currentTime)
        assertEquals(listOf(noPermissionMessage()), shownErrors)
    }

    @Test
    fun `a refusal is retried once when the bili auto source search came up empty`() = runTest {
        autoBiliEnabled = true
        val biliSource = SongUrlResult.Success(url = "https://upos.example/bili.m4s")
        autoBiliAnswers += listOf(null, biliSource)

        val result = resolver().resolveSongUrl(SONG)

        assertSame(biliSource, result)
        assertEquals(2, autoBiliSearches)
        assertEquals(6, requestedLevels.size)
        assertEquals(250L, currentTime)
        assertTrue(shownErrors.isEmpty())
    }

    @Test
    fun `a refusal is reported once after the retried bili search also finds nothing`() = runTest {
        autoBiliEnabled = true

        val result = resolver().resolveSongUrl(SONG)

        assertSame(SongUrlResult.Failure, result)
        assertEquals(6, requestedLevels.size)
        assertEquals(listOf(noPermissionMessage()), shownErrors)
    }

    @Test
    fun `a refusal stays final when listen together defers the bili search`() = runTest {
        autoBiliEnabled = true
        `when`(listenTogetherGate.isAudioLinkFallbackEnabled()).thenReturn(true)

        val result = resolver().resolveSongUrl(SONG)

        assertSame(SongUrlResult.Failure, result)
        assertEquals(0, autoBiliSearches)
        assertEquals(3, requestedLevels.size)
        assertEquals(0L, currentTime)
    }

    @Test
    fun `alternate sources are deferred only while a listener shares the room audio link`() = runTest {
        val resolver = resolver()
        assertFalse(resolver.defersNeteaseAlternateSources())

        `when`(listenTogetherGate.isAudioLinkFallbackEnabled()).thenReturn(true)

        assertTrue(resolver.defersNeteaseAlternateSources())
    }

    @Test
    fun `an empty url without a refusal is retried once`() = runTest {
        respond = { NO_URL }

        val result = resolver().resolveSongUrl(SONG)

        assertSame(SongUrlResult.Failure, result)
        assertEquals(6, requestedLevels.size)
        assertEquals(250L, currentTime)
        assertEquals(listOf("res-${CoreCommonR.string.error_no_play_url}"), shownErrors)
    }

    @Test
    fun `a network error keeps the full retry ladder`() = runTest {
        respond = { throw IOException("connection reset") }

        val result = resolver().resolveSongUrl(SONG)

        assertSame(SongUrlResult.Failure, result)
        assertEquals(SONG_URL_RESOLUTION_RETRY_COUNT + 1, requestedLevels.size)
        assertEquals(3_750L, currentTime)
    }

    @Test
    fun `listen together keeps suppressing the resolver error`() = runTest {
        `when`(listenTogetherGate.isAudioLinkFallbackEnabled()).thenReturn(true)

        val result = resolver().resolveSongUrl(SONG)

        assertSame(SongUrlResult.Failure, result)
        assertEquals(3, requestedLevels.size)
        assertTrue(shownErrors.isEmpty())
    }

    @Test
    fun `playback reuses the refusal of the prefetch it waited for`() = runTest {
        val gate = CompletableDeferred<SongUrlResult>()
        val prefetchPort = FakeGenericUrlPrefetchPort(this).apply {
            playlist = listOf(SONG.copy(id = 2L), SONG)
            cacheKeyOf = { CACHE_KEY }
            failureKind = SongUrlFailureKind.DEFINITIVE
            resolve = { gate.await() }
        }
        val prefetch = prefetchOwner(prefetchPort)
        prefetch.prefetchNextTrack()
        runCurrent()

        val budget = SongUrlRetryBudget()
        val playback = async { resolver(prefetch).resolveSongUrl(SONG, retryBudget = budget) }
        runCurrent()
        gate.complete(SongUrlResult.Failure)

        assertSame(SongUrlResult.Failure, playback.await())
        assertTrue("the prefetch verdict is not resolved again", requestedLevels.isEmpty())
        assertEquals("mods still hear why", PlaybackLimit(PlaybackLimit.Kind.Refused, ModFailure.Unavailable.id), budget.limit)
        assertEquals(listOf(noPermissionMessage()), shownErrors)
    }

    @Test
    fun `a mod replaces a refused song before the bili search`() = runTest {
        autoBiliEnabled = true
        modAudio.afterFailure = STREAM

        val result = resolver().resolveSongUrl(SONG) as SongUrlResult.Success

        assertEquals(STREAM.url, result.url)
        assertEquals(STREAM.cacheKey, result.cacheKeyOverride)
        assertEquals(PlaybackAudioSource.MOD, result.audioInfo?.source)
        assertEquals("the cache knows which mod it came from", "mod:com.example.demo", result.representationIdentity)
        assertEquals(0, autoBiliSearches)
        assertEquals(listOf(true), modAudio.asked)
        assertTrue(shownErrors.isEmpty())
    }

    @Test
    fun `a mod that found nothing the first time is asked once more`() = runTest {
        modAudio.afterFailure = STREAM
        modAudio.misses = 1

        val result = resolver().resolveSongUrl(SONG) as SongUrlResult.Success

        assertEquals(STREAM.url, result.url)
        assertEquals(listOf(true, true), modAudio.asked)
        assertEquals(250L, currentTime)
        assertTrue(shownErrors.isEmpty())
    }

    @Test
    fun `a mod is also asked when the platform gives no address`() = runTest {
        respond = { NO_URL }
        modAudio.afterFailure = STREAM

        assertEquals(STREAM.url, (resolver().resolveSongUrl(SONG) as SongUrlResult.Success).url)
    }

    @Test
    fun `a preferred mod is asked before the platform`() = runTest {
        modAudio.beforePlatform = STREAM

        assertEquals(STREAM.url, (resolver().resolveSongUrl(SONG) as SongUrlResult.Success).url)
        assertTrue(requestedLevels.isEmpty())
    }

    @Test
    fun `a mod is asked once after bilibili used up its retries`() = runTest {
        modAudio.afterFailure = STREAM

        val result = resolver().resolveSongUrl(BILI_SONG) as SongUrlResult.Success

        assertEquals(STREAM.url, result.url)
        assertEquals(STREAM.cacheKey, result.cacheKeyOverride)
        assertEquals(SONG_URL_RESOLUTION_RETRY_COUNT + 1, biliAttempts)
        assertEquals(listOf(true), modAudio.asked)
        assertTrue("nothing went wrong for the user", shownErrors.isEmpty())
    }

    @Test
    fun `the bilibili error is shown when the mod has nothing either`() = runTest {
        modAudio.afterFailure = STREAM
        modAudio.misses = 1

        assertSame(SongUrlResult.Failure, resolver().resolveSongUrl(BILI_SONG))

        assertEquals(listOf(true), modAudio.asked)
        assertEquals(listOf("bili"), shownErrors)
    }

    @Test
    fun `mods are left alone while bilibili can play the song`() = runTest {
        val own = SongUrlResult.Success(url = "https://upos.example/own.m4s")
        modAudio.afterFailure = STREAM
        respondBili = { if (biliAttempts == 1) SongUrlResult.Failure else own }

        assertSame(own, resolver().resolveSongUrl(BILI_SONG))
        assertTrue(modAudio.asked.isEmpty() && shownErrors.isEmpty())
    }

    @Test
    fun `mods wait behind the room audio link like other alternate sources`() = runTest {
        `when`(listenTogetherGate.isAudioLinkFallbackEnabled()).thenReturn(true)
        modAudio.beforePlatform = STREAM
        modAudio.afterFailure = STREAM

        assertSame(SongUrlResult.Failure, resolver().resolveSongUrl(SONG))
        assertSame(SongUrlResult.Failure, resolver().resolveSongUrl(BILI_SONG))
        assertTrue(modAudio.asked.isEmpty())
    }

    @Test
    fun `a cached copy is played without searching elsewhere when the platform refuses`() = runTest {
        cachedCopy = CACHED
        autoBiliEnabled = true
        modAudio.afterFailure = STREAM

        assertSame(CACHED, resolver().resolveSongUrl(SONG))

        assertTrue(modAudio.asked.isEmpty())
        assertEquals(0, autoBiliSearches)
        assertTrue(shownErrors.isEmpty())
    }

    @Test
    fun `a preferred mod still wins over a cached copy that awaits a better quality`() = runTest {
        cachedCopy = CACHED
        modAudio.beforePlatform = STREAM

        assertEquals(STREAM.url, (resolver().resolveSongUrl(SONG) as SongUrlResult.Success).url)
    }

    @Test
    fun `other cached qualities step back whenever a mod decides about the audio`() = runTest {
        val steppedBack = mutableListOf<Boolean>()
        val completeCache = mock(CompletePlaybackCache::class.java, Answer<Any?> { invocation ->
            if (invocation.method.name.startsWith("find")) {
                steppedBack += invocation.getArgument<() -> Boolean>(MODS_GO_FIRST_ARGUMENT)()
                CachedSongPlayback(CACHED, playNow = true)
            } else {
                RETURNS_DEFAULTS.answer(invocation)
            }
        })
        val resolver = resolver(completeCache = completeCache)

        modAudio.afterFailure = STREAM
        resolver.resolveSongUrl(SONG)
        modAudio.beforePlatform = STREAM
        resolver.resolveSongUrl(SONG)
        modAudio.beforePlatform = null
        resolver.resolveSongUrl(MOD_SONG)
        qualityChosenByMod = true
        resolver.resolveSongUrl(SONG)

        assertEquals(listOf(false, true, true, true), steppedBack)
        assertTrue("a complete copy is played without asking anyone", modAudio.asked.isEmpty() && requestedLevels.isEmpty())
    }

    @Test
    fun `a song of a missing mod is reported once and never sent to netease`() = runTest {
        modAudio.own = { throw ModUnavailableException() }

        assertSame(SongUrlResult.Failure, resolver().resolveSongUrl(MOD_SONG))

        assertTrue(requestedLevels.isEmpty())
        assertEquals(0L, currentTime)
        assertEquals(listOf("res-${CoreCommonR.string.mod_song_unavailable}"), shownErrors)
    }

    @Test
    fun `a prefetch that found the mod missing does not blame netease`() = runTest {
        modAudio.own = { throw ModUnavailableException() }
        val gate = CompletableDeferred<SongUrlResult>()
        val prefetch = prefetchOwner(FakeGenericUrlPrefetchPort(this).apply {
            playlist = listOf(SONG.copy(id = 2L), MOD_SONG)
            cacheKeyOf = { CACHE_KEY }
            failureKind = SongUrlFailureKind.DEFINITIVE
            resolve = { gate.await() }
        })
        prefetch.prefetchNextTrack()
        runCurrent()

        val playback = async { resolver(prefetch).resolveSongUrl(MOD_SONG) }
        runCurrent()
        gate.complete(SongUrlResult.Failure)

        assertSame(SongUrlResult.Failure, playback.await())
        assertEquals(listOf("res-${CoreCommonR.string.mod_song_unavailable}"), shownErrors)
    }

    @Test
    fun `a failing mod source is retried once then reported`() = runTest {
        assertSame(SongUrlResult.Failure, resolver().resolveSongUrl(MOD_SONG))
        assertEquals(250L, currentTime)
        assertEquals(1, shownErrors.size)

        modAudio.own = { STREAM }
        val played = resolver().resolveSongUrl(MOD_SONG) as SongUrlResult.Success
        assertEquals(STREAM.url, played.url)
        assertEquals(STREAM.cacheKey, played.cacheKeyOverride)
    }

    @Test
    fun `server answers are classified by how final they are`() {
        assertSame(SongUrlFailureKind.DEFINITIVE, neteaseFailureKind(FailureReason.NO_PERMISSION))
        assertSame(SongUrlFailureKind.UNCONFIRMED, neteaseFailureKind(FailureReason.NO_PLAY_URL))
        assertSame(SongUrlFailureKind.TRANSIENT, neteaseFailureKind(FailureReason.UNKNOWN))
        assertSame(SongUrlFailureKind.TRANSIENT, neteaseFailureKind(null))
    }

    @Test
    fun `a login-required answer tries another saved account and releases its temporary client`() = runTest {
        respond = { LOGIN_REQUIRED }
        val alternate = mock(NeteaseClient::class.java, Answer<Any?> { invocation ->
            if (invocation.method.name == "getSongDownloadUrl") FULL else RETURNS_DEFAULTS.answer(invocation)
        })
        val withAlternates = NeteasePlaybackUrls(
            engine = engine,
            neteaseClient = { client },
            trafficAwarePlaybackQuality = quality,
            neteaseFallbackResolver = fallback,
            listenTogetherStreams = listenTogetherStreams,
            events = events,
            mods = mods,
            alternateAccountClients = { listOf({ alternate }) }
        )

        val result = withAlternates.getNeteaseSongUrl(SONG)

        assertTrue(result is SongUrlResult.Success)
        assertEquals("https://n.test/a.mp3", (result as SongUrlResult.Success).url)
        org.mockito.Mockito.verify(alternate).evictConnections()
        assertEquals(0L, currentTime)
    }

    private fun noPermissionMessage() = "res-${CoreCommonR.string.player_netease_no_permission_switch_platform}"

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

    private var qualityChosenByMod = false
    private val mediaItems = mock(PlaybackMediaItems::class.java, Answer<Any?> { invocation ->
        when {
            invocation.method.name.startsWith("computeCacheKey") -> CACHE_KEY
            invocation.method.name.startsWith("isQualityChosenByMod") -> qualityChosenByMod
            else -> RETURNS_DEFAULTS.answer(invocation)
        }
    })

    private fun resolver(
        prefetch: GenericUrlPrefetchOwner = mock(GenericUrlPrefetchOwner::class.java),
        completeCache: CompletePlaybackCache = CompletePlaybackCache(engine, mediaItems, urlCache, recheck)
    ) = SongUrlResolver(
        engine = engine,
        currentMedia = CurrentPlaybackMediaOwner(),
        playbackAttempt = PlaybackAttemptOwner(Any()) { 0L },
        listenTogetherGate = listenTogetherGate,
        listenTogetherStreams = listenTogetherStreams,
        playbackMediaItems = mediaItems,
        completeCache = completeCache,
        localPlayback = mock(LocalPlaybackUrls::class.java),
        genericUrlPrefetch = prefetch,
        storagePermissionEvents = mock(StoragePermissionEvents::class.java),
        serverPlayback = mock(ServerPlayback::class.java),
        netease = netease,
        bili = bili,
        youtube = mock(YouTubePlaybackUrls::class.java),
        mods = mods
    )

    private companion object {
        val STREAM = ModStream("https://cdn.example/a.flac", quality = "lossless", sourceName = "demo", cacheKey = "mod-a", origin = "com.example.demo")
        val MOD_SONG = ModSongRef("com.example.demo", "1").let { ref ->
            SongItem(ref.numericId, "song", "artist", "album", 0L, 1_000L, null, ref.mediaUri, channelId = "mod", audioId = ref.audioId)
        }
        val BILI_SONG = SongItem(7L, "video", "up", "Bilibili", 0L, 1_000L, null, channelId = "bilibili")
        const val CACHE_KEY = "netease-1-exhigh"

        /** find 的第几个参数说明这首歌要先听模组的 */
        const val MODS_GO_FIRST_ARGUMENT = 4
        val CACHED = SongUrlResult.Success(
            url = "http://offline.cache/$CACHE_KEY",
            audioInfo = PlaybackAudioInfo(source = PlaybackAudioSource.NETEASE, qualityKey = "standard"),
            cacheKeyOverride = CACHE_KEY
        )
        const val NO_COPYRIGHT = """{"code":200,"data":[{"id":1,"url":null,"code":404}]}"""
        const val NO_URL = """{"code":200,"data":[{"id":1,"url":null,"code":200}]}"""
        const val LOGIN_REQUIRED = """{"code":301,"msg":"login"}"""
        const val FULL = """{"code":200,"data":[{"id":1,"url":"http://n.test/a.mp3","code":200,"time":180000}]}"""
        val SONG = SongItem(
            id = 1L,
            name = "Unavailable",
            artist = "Artist",
            album = "Album",
            albumId = 10L,
            durationMs = 180_000L,
            coverUrl = null
        )
    }
}
