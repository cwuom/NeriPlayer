package moe.ouom.neriplayer.core.player.url.resolve

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.core.player.url.cache.CachedQualityRecheck
import moe.ouom.neriplayer.core.player.url.cache.PlaybackMediaItems
import moe.ouom.neriplayer.core.player.url.cache.PlaybackUrlCache
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.stubbing.Answer

class CompletePlaybackCacheTest {
    private val complete = mutableMapOf<String, SongUrlResult.Success>()
    private val readKeys = mutableListOf<String>()
    private var siblings = listOf("sibling-a", "sibling-b")
    private var lowerSiblings = emptyList<String>()
    private var reachesSelectedQuality = true
    private val items = mock(PlaybackMediaItems::class.java, Answer<Any?> { invocation ->
        when {
            invocation.method.name.startsWith("reusableCacheKeys") ->
                if (invocation.getArgument(2)) siblings + lowerSiblings else siblings
            invocation.method.name.startsWith("computeCacheKey") -> "normal-youtube"
            invocation.method.name.startsWith("reachesSelectedQuality") -> reachesSelectedQuality
            else -> RETURNS_DEFAULTS.answer(invocation)
        }
    })
    private val urlCache = mock(PlaybackUrlCache::class.java, Answer<Any?> { invocation ->
        if (invocation.method.name.startsWith("tryReadVerifiedOfflineCacheResult")) {
            val key = invocation.getArgument<String>(0)
            readKeys += key
            complete[key]
        } else {
            RETURNS_DEFAULTS.answer(invocation)
        }
    })
    private val recheck = mock(CachedQualityRecheck::class.java)
    private var online = true
    private val application = mock(Application::class.java, Answer<Any?> { invocation ->
        if (online && invocation.method.name == "getSystemService") connectedNetwork() else RETURNS_DEFAULTS.answer(invocation)
    })
    private val cache = CompletePlaybackCache(
        engine = mock(PlayerEngineHandles::class.java).also {
            `when`(it.application).thenReturn(application)
        },
        playbackMediaItems = items,
        playbackUrlCache = urlCache,
        qualityRecheck = recheck
    )

    @Test
    fun `the current key wins without looking further`() = runTest {
        cached(PRIMARY)
        cached("sibling-a")

        assertEquals(PRIMARY, find()?.result?.cacheKeyOverride)
        assertEquals(listOf(PRIMARY), readKeys)
    }

    @Test
    fun `a complete copy under a sibling key plays at once`() = runTest {
        cached("sibling-b")

        val found = requireNotNull(find())

        assertTrue(found.playNow)
        assertEquals("sibling-b", found.result.cacheKeyOverride)
    }

    @Test
    fun `a downgraded copy under a sibling key is upgraded too`() = runTest {
        cached("sibling-a")
        assertTrue(requireNotNull(find()).playNow)
        verify(recheck).checkInBackground(SONG, "sibling-a", complete.getValue("sibling-a").audioInfo)

        `when`(recheck.hasBetterQualityOnline("sibling-a")).thenReturn(true)
        val found = requireNotNull(find())

        assertFalse(found.playNow)
        assertEquals("lossless", resolvedQuality(found, resolved("lossless")))
        verify(recheck, never()).settle("sibling-a")
        assertEquals("exhigh", resolvedQuality(found, SongUrlResult.Failure))
        verify(recheck).settle("sibling-a")
    }

    @Test
    fun `a lower quality copy is only the fallback while online`() = runTest {
        lowerSiblings = listOf("lower")
        cached("lower")

        val found = requireNotNull(find())

        assertFalse(found.playNow)
        assertEquals("exhigh", resolvedQuality(found, SongUrlResult.Failure))
        assertEquals("exhigh", resolvedQuality(found, resolved("exhigh")))
        assertEquals("lossless", resolvedQuality(found, resolved("lossless")))

        online = false
        assertTrue("offline it is the best there is", requireNotNull(find()).playNow)
    }

    @Test
    fun `only a copy of another quality lets a preferred mod go first and never offline`() = runTest {
        cached("sibling-a")
        assertTrue(requireNotNull(find()).yieldsToMods)

        online = false
        assertFalse(requireNotNull(find()).yieldsToMods)

        online = true
        cached(PRIMARY)
        assertFalse(requireNotNull(find()).yieldsToMods)
    }

    @Test
    fun `a lower copy of a mod song gives way only to a better one`() = runTest {
        lowerSiblings = listOf("lower")
        cached("lower", source = PlaybackAudioSource.MOD)

        val found = requireNotNull(find(song = MOD_SONG))

        assertFalse(found.playNow)
        assertTrue("one attempt is enough with audio at hand", found.awaitsBetterQuality)
        for (notBetter in listOf("standard", "exhigh")) {
            assertSame(found.result, cache.chooseAfterResolve(PRIMARY, found, resolved(notBetter, PlaybackAudioSource.MOD)))
        }
        assertEquals("lossless", resolvedQuality(found, resolved("lossless", PlaybackAudioSource.MOD)))
    }

    @Test
    fun `a mod copy that is worse than its key says is only the fallback while online`() = runTest {
        cached("sibling-a", source = PlaybackAudioSource.MOD)
        reachesSelectedQuality = false

        val found = requireNotNull(find(song = MOD_SONG))
        assertFalse(found.playNow)
        assertEquals("sibling-a", found.result.cacheKeyOverride)

        online = false
        assertTrue(requireNotNull(find(song = MOD_SONG)).playNow)
    }

    @Test
    fun `audio of another platform under a sibling key is not this recording`() = runTest {
        cached("sibling-a", source = PlaybackAudioSource.BILIBILI)

        assertNull(find())
    }

    @Test
    fun `a retry that names its own stream does not fall back to siblings`() = runTest {
        cached("sibling-a")

        assertNull(find(recovery = YouTubePlaybackRecoveryStrategy("medium", requireDirect = true, preferM4a = false)))
        assertEquals(listOf(PRIMARY), readKeys)
    }

    @Test
    fun `an m4a request plays a normal youtube copy only when it is m4a`() = runTest {
        cached("normal-youtube", mime = "audio/webm; codecs=opus", source = PlaybackAudioSource.YOUTUBE_MUSIC)
        assertFalse(requireNotNull(find(requireM4a = true)).playNow)

        cached("normal-youtube", mime = "audio/mp4; codecs=mp4a", source = PlaybackAudioSource.YOUTUBE_MUSIC)
        assertTrue(requireNotNull(find(requireM4a = true)).playNow)
    }

    @Test
    fun `a downgraded copy waits for the better quality and stays the fallback`() = runTest {
        cached(PRIMARY)
        `when`(recheck.hasBetterQualityOnline(PRIMARY)).thenReturn(true)

        val found = requireNotNull(find())

        assertFalse(found.playNow)
        // 预取问到更好的以后，正式播放还要能看到标记，否则又会直接放旧音质
        assertEquals("lossless", resolvedQuality(found, resolved("lossless")))
        verify(recheck, never()).settle(PRIMARY)
        assertEquals("exhigh", resolvedQuality(found, resolved("exhigh")))
        assertEquals("exhigh", resolvedQuality(found, resolved("lossless").copy(isPreviewClip = true)))
        assertEquals("exhigh", resolvedQuality(found, resolved("lossless", PlaybackAudioSource.LOCAL)))
        assertEquals("exhigh", resolvedQuality(found, SongUrlResult.Failure))
        verify(recheck, times(4)).settle(PRIMARY)
    }

    @Test
    fun `an m4a fallback never overrides what was resolved`() = runTest {
        cached("normal-youtube", mime = "audio/webm", source = PlaybackAudioSource.YOUTUBE_MUSIC)
        val found = requireNotNull(find(requireM4a = true))

        assertSame(SongUrlResult.Failure, cache.chooseAfterResolve(PRIMARY, found, SongUrlResult.Failure))
        verify(recheck, never()).settle(PRIMARY)
    }

    private fun connectedNetwork(): ConnectivityManager {
        val network = mock(Network::class.java)
        val capabilities = mock(NetworkCapabilities::class.java)
        `when`(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)).thenReturn(true)
        `when`(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)).thenReturn(true)
        return mock(ConnectivityManager::class.java).also {
            `when`(it.activeNetwork).thenReturn(network)
            `when`(it.getNetworkCapabilities(network)).thenReturn(capabilities)
        }
    }

    private fun resolvedQuality(found: CachedSongPlayback, resolved: SongUrlResult): String? =
        (cache.chooseAfterResolve(PRIMARY, found, resolved) as SongUrlResult.Success).audioInfo?.qualityKey

    private fun resolved(quality: String, source: PlaybackAudioSource = PlaybackAudioSource.NETEASE) =
        SongUrlResult.Success(
            url = "https://example.test/$quality",
            audioInfo = PlaybackAudioInfo(source = source, qualityKey = quality)
        )

    private suspend fun find(
        requireM4a: Boolean = false,
        recovery: YouTubePlaybackRecoveryStrategy? = null,
        song: SongItem = SONG
    ) = cache.find(song, PRIMARY, requireM4a, recovery) { true }

    private fun cached(
        key: String,
        mime: String = "audio/mpeg",
        source: PlaybackAudioSource = PlaybackAudioSource.NETEASE
    ) {
        complete[key] = SongUrlResult.Success(
            url = "http://offline.cache/$key",
            mimeType = mime,
            audioInfo = PlaybackAudioInfo(source = source, qualityKey = "exhigh", mimeType = mime),
            cacheKeyOverride = key
        )
    }

    private companion object {
        const val PRIMARY = "netease-1-exhigh"
        val SONG = SongItem(1L, "Song", "Artist", "Album", 1L, 1_000L, null)
        val MOD_SONG = ModSongRef("com.example.demo", "1").let { ref ->
            SONG.copy(channelId = ModSongRef.CHANNEL, audioId = ref.audioId, mediaUri = ref.mediaUri)
        }
    }
}
