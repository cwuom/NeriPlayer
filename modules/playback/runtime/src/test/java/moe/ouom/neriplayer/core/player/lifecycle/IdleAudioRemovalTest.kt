@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.lifecycle

import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.DefaultContentMetadata
import java.util.TreeSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.core.player.lifecycle.quality.IdleAudioRemoval
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.url.cache.PlaybackUrlCache
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.data.history.PlayHistoryRepository
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer

@OptIn(ExperimentalCoroutinesApi::class)
class IdleAudioRemovalTest {
    private val stored = linkedMapOf("old-1" to 10L, "old-2" to 20L, "old-3" to 30L, "keep" to 40L)
    private var onRemove: () -> Unit = {}
    private var maxCacheSize = 1_000L
    private val owner = mock(PlaybackMediaCacheOwner::class.java, Answer<Any?> { invocation ->
        when (invocation.method.name) {
            "getMaxCacheSize" -> maxCacheSize
            "removeWhileEnabled" -> (maxCacheSize != 0L).also { enabled ->
                if (enabled) invocation.getArgument<Cache>(0).removeResource(invocation.getArgument(1))
            }
            else -> RETURNS_DEFAULTS.answer(invocation)
        }
    })
    private val cache: Cache = mock(Cache::class.java, Answer<Any?> { invocation ->
        when (invocation.method.name) {
            "getKeys" -> stored.keys.toSet()
            "getCachedSpans" -> TreeSet<CacheSpan>().apply {
                val key = invocation.getArgument<String>(0)
                stored[key]?.takeIf { it > 0L }?.let { add(CacheSpan(key, 0L, it)) }
            }
            "getContentMetadata" -> DefaultContentMetadata.EMPTY
            "removeResource" -> {
                stored.remove(invocation.getArgument<String>(0))
                onRemove()
                null
            }
            else -> RETURNS_DEFAULTS.answer(invocation)
        }
    })
    private val engine = mock(PlayerEngineHandles::class.java, Answer<Any?> { invocation ->
        when (invocation.method.name) {
            "getCache", "awaitPlaybackMediaCache" -> cache
            "getPlaybackMediaCacheOwner" -> owner
            else -> RETURNS_DEFAULTS.answer(invocation)
        }
    })
    private val nowPlaying = NowPlayingStateOwner()
    private val urlCache = mock(PlaybackUrlCache::class.java)
    private val lock = Any()
    private val maintenance = StorageCacheMaintenance(
        engine = engine,
        nowPlaying = nowPlaying,
        currentMedia = CurrentPlaybackMediaOwner(),
        playbackAttempt = PlaybackAttemptOwner(lock) { 0L },
        storageCachePlaybackLock = lock,
        historyRepo = { mock(PlayHistoryRepository::class.java) },
        urlCache = urlCache
    )

    @Test
    fun `only the asked number of expired songs is removed`() = onMain {
        assertEquals(IdleAudioRemoval(2, 30L, hasMore = true), maintenance.removeIdleAudio(2, ::isExpired))
        assertEquals(IdleAudioRemoval(1, 30L, hasMore = false), maintenance.removeIdleAudio(2, ::isExpired))
        assertEquals(IdleAudioRemoval.NOTHING, maintenance.removeIdleAudio(2, ::isExpired))
        assertEquals(setOf("keep"), stored.keys)
    }

    @Test
    fun `the audio being played is never removed`() = onMain {
        `when`(urlCache.currentPlaybackCacheKeyForRecovery()).thenReturn("old-1")

        assertEquals(IdleAudioRemoval(2, 50L, hasMore = false), maintenance.removeIdleAudio(5, ::isExpired))
        assertEquals(setOf("old-1", "keep"), stored.keys)
    }

    @Test
    fun `a track change stops the round at once`() = onMain {
        onRemove = { nowPlaying.publishCurrentSong(SongItem(1L, "Next", "Artist", "Album", 1L, 1_000L, null)) }

        assertEquals(IdleAudioRemoval(1, 10L, hasMore = true), maintenance.removeIdleAudio(3, ::isExpired))
        assertEquals(setOf("old-2", "old-3", "keep"), stored.keys)
    }

    @Test
    fun `no version of the song being played is removed`() = onMain {
        stored.clear()
        stored += mapOf("netease-1-lossless" to 10L, "netease-12-lossless" to 20L)
        nowPlaying.publishCurrentSong(SongItem(1L, "Now", "Artist", "Album", 1L, 1_000L, null))

        assertEquals(IdleAudioRemoval(1, 20L, hasMore = false), maintenance.removeIdleAudio(5) { true })
        assertEquals(setOf("netease-1-lossless"), stored.keys)
    }

    @Test
    fun `entries without audio do not use up the round`() = onMain {
        stored.clear()
        stored += mapOf("old-1" to 0L, "old-2" to 0L, "old-3" to 30L)

        assertEquals(IdleAudioRemoval(1, 30L, hasMore = false), maintenance.removeIdleAudio(1, ::isExpired))
        assertEquals(IdleAudioRemoval.NOTHING, maintenance.removeIdleAudio(1, ::isExpired))
    }

    @Test
    fun `a disabled cache keeps what it has`() = onMain {
        maxCacheSize = 0L

        assertEquals(IdleAudioRemoval.NOTHING, maintenance.removeIdleAudio(3, ::isExpired))
        assertEquals(4, stored.size)
    }

    @Test
    fun `turning the cache off stops the round`() = onMain {
        onRemove = { maxCacheSize = 0L }

        assertEquals(IdleAudioRemoval(1, 10L, hasMore = true), maintenance.removeIdleAudio(3, ::isExpired))
        assertEquals(setOf("old-2", "old-3", "keep"), stored.keys)
    }

    private fun isExpired(key: String) = key.startsWith("old-")

    private fun onMain(check: suspend () -> Unit) = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            check()
        } finally {
            Dispatchers.resetMain()
        }
    }
}
