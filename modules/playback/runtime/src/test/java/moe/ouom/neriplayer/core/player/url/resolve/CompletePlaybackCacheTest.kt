package moe.ouom.neriplayer.core.player.url.resolve

import android.app.Application
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.core.player.url.cache.PlaybackMediaItems
import moe.ouom.neriplayer.core.player.url.cache.PlaybackUrlCache
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer

class CompletePlaybackCacheTest {
    private val complete = mutableMapOf<String, SongUrlResult.Success>()
    private val readKeys = mutableListOf<String>()
    private var siblings = listOf("sibling-a", "sibling-b")
    private val items = mock(PlaybackMediaItems::class.java, Answer<Any?> { invocation ->
        when {
            invocation.method.name.startsWith("reusableCacheKeys") -> siblings
            invocation.method.name.startsWith("computeCacheKey") -> "normal-youtube"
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
    private val cache = CompletePlaybackCache(
        engine = mock(PlayerEngineHandles::class.java).also {
            `when`(it.application).thenReturn(mock(Application::class.java))
        },
        playbackMediaItems = items,
        playbackUrlCache = urlCache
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

    private suspend fun find(
        requireM4a: Boolean = false,
        recovery: YouTubePlaybackRecoveryStrategy? = null
    ) = cache.find(SONG, PRIMARY, requireM4a, recovery) { true }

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
    }
}
