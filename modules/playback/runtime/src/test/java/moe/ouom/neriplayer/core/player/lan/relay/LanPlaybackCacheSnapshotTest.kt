@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan.relay

import android.content.Context
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.url.CACHED_PLAYBACK_CACHE_UNSAFE_METADATA_KEY
import moe.ouom.neriplayer.core.player.url.cachedPlaybackDescriptorFromAudioInfo
import moe.ouom.neriplayer.core.player.url.writeCachedPlaybackDescriptor
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanPlaybackCacheSnapshotTest {
    @get:Rule val temporary = TemporaryFolder()
    private val key = "netease-42-lossless"
    private val bytes = ByteArray(128 * 1024 + 19) { (it % 251).toByte() }
    private val info = PlaybackAudioInfo(PlaybackAudioSource.NETEASE, qualityKey = "lossless", mimeType = "audio/flac")
    private val representation = "netease-lossless-resource"

    @Before fun availableStorage() {
        ShadowStatFs.registerStats(temporary.root, 100_000, 90_000, 80_000)
    }

    @Test fun completeCacheProducesAnIndependentExactSnapshotWithoutAnUpstream() = withCache { cache ->
        store(cache)
        val directory = temporary.newFolder()
        val progress = mutableListOf<Long>()
        val snapshot = LanPlaybackCacheSnapshot.create(cache, key, directory, info, bytes.size.toLong(),
            representation, { true }) { received, _ -> progress += received }
        assertNotNull("a complete verified cache should avoid the network", snapshot)
        val ready = requireNotNull(snapshot)
        try {
            assertArrayEquals(bytes, ready.file.readBytes())
            assertEquals(bytes.size.toLong(), ready.byteLength)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }, ready.sha256)
            assertEquals(bytes.size.toLong(), progress.last())
            assertEquals(bytes.size.toLong(), cache.cacheSpace)
            cache.removeResource(key)
            assertArrayEquals(bytes, ready.file.readBytes())
        } finally { ready.close() }
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun gapsAndMissingDescriptorsDoNotEvictOrModifyTheCache() = withCache { cache ->
        store(cache, split = true)
        val second = cache.getCachedSpans(key).last()
        cache.removeSpan(second)
        val remaining = cache.getCachedSpans(key).toList()
        val directory = temporary.newFolder()
        assertNull(LanPlaybackCacheSnapshot.create(cache, key, directory, info, bytes.size.toLong(), representation, { true }))
        assertEquals(remaining, cache.getCachedSpans(key).toList())
        assertTrue(directory.listFiles()!!.isEmpty())
        cache.removeResource(key)
        storeBytes(cache, 0, bytes)
        setLength(cache)
        assertNull(LanPlaybackCacheSnapshot.create(cache, key, directory, info, bytes.size.toLong(), representation, { true }))
        assertEquals(bytes.size.toLong(), cache.cacheSpace)
    }

    @Test fun unsafeOrDifferentRepresentationsAreNeverReused() = withCache { cache ->
        store(cache)
        val directory = temporary.newFolder()
        assertNull(LanPlaybackCacheSnapshot.create(cache, key, directory, info.copy(qualityKey = "standard"),
            bytes.size.toLong(), representation, { true }))
        assertNull(LanPlaybackCacheSnapshot.create(cache, key, directory, info, bytes.size.toLong(), "different-resource", { true }))
        cache.applyContentMetadataMutations(key, ContentMetadataMutations()
            .set(CACHED_PLAYBACK_CACHE_UNSAFE_METADATA_KEY, "1"))
        assertNull(LanPlaybackCacheSnapshot.create(cache, key, directory, info, bytes.size.toLong(), representation, { true }))
        assertEquals(bytes.size.toLong(), cache.cacheSpace)
        assertEquals("1", cache.getContentMetadata(key).get(CACHED_PLAYBACK_CACHE_UNSAFE_METADATA_KEY, ""))
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun changingTheDescriptorDuringCopyDiscardsTheSnapshot() = withCache { cache ->
        store(cache)
        val directory = temporary.newFolder()
        var changed = false
        val snapshot = LanPlaybackCacheSnapshot.create(cache, key, directory, info, bytes.size.toLong(), representation, { true }) { received, _ ->
            if (received > 0 && !changed) {
                changed = true
                cache.writeCachedPlaybackDescriptor(key, cachedPlaybackDescriptorFromAudioInfo(info, bytes.size.toLong(), "new-resource"))
            }
        }
        assertTrue("the cache must actually have been read", changed)
        assertNull(snapshot)
        assertTrue(directory.listFiles()!!.isEmpty())
        assertEquals(bytes.size.toLong(), cache.cacheSpace)
    }

    @Test fun evictionDuringCopyDiscardsTheSnapshotInsteadOfOpeningTheNetwork() = withCache { cache ->
        store(cache, split = true)
        val directory = temporary.newFolder()
        val second = cache.getCachedSpans(key).last()
        var removed = false
        val snapshot = LanPlaybackCacheSnapshot.create(cache, key, directory, info, bytes.size.toLong(), representation, { true }) { received, _ ->
            if (received > 0 && !removed) {
                removed = true
                cache.removeSpan(second)
            }
        }
        assertTrue("eviction must occur after reading starts", removed)
        assertNull(snapshot)
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun cancellationAndReplacedCacheOwnersCannotLeaveAReadyFile() = withCache { cache ->
        store(cache)
        val directory = temporary.newFolder()
        val cancelled = runCatching {
            LanPlaybackCacheSnapshot.create(cache, key, directory, info, bytes.size.toLong(), representation, { true }) { received, _ ->
                if (received > 0) throw CancellationException("cancel snapshot")
            }
        }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
        assertTrue(directory.listFiles()!!.isEmpty())
        var current = true
        val snapshot = LanPlaybackCacheSnapshot.create(cache, key, directory, info, bytes.size.toLong(), representation, { current }) { received, _ ->
            if (received > 0) current = false
        }
        assertFalse("ownership should change during the copy", current)
        assertNull(snapshot)
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    private fun withCache(block: suspend (SimpleCache) -> Unit) = runBlocking {
        val provider = StandaloneDatabaseProvider(ApplicationProvider.getApplicationContext<Context>())
        val cache = SimpleCache(temporary.newFolder(), NoOpCacheEvictor(), provider)
        try { block(cache) } finally { cache.release(); provider.close() }
    }

    private fun store(cache: SimpleCache, split: Boolean = false) {
        if (split) {
            storeBytes(cache, 0, bytes.copyOfRange(0, 64 * 1024))
            storeBytes(cache, 64 * 1024L, bytes.copyOfRange(64 * 1024, bytes.size))
        } else storeBytes(cache, 0, bytes)
        setLength(cache)
        cache.writeCachedPlaybackDescriptor(key, cachedPlaybackDescriptorFromAudioInfo(info, bytes.size.toLong(), representation))
    }

    private fun setLength(cache: SimpleCache) {
        cache.applyContentMetadataMutations(key, ContentMetadataMutations().apply {
            ContentMetadataMutations.setContentLength(this, bytes.size.toLong())
        })
    }

    private fun storeBytes(cache: SimpleCache, offset: Long, content: ByteArray) {
        val hole = cache.startReadWrite(key, offset, content.size.toLong())
        try {
            val file = cache.startFile(key, offset, content.size.toLong())
            file.writeBytes(content)
            cache.commitFile(file, content.size.toLong())
        } finally { cache.releaseHoleSpan(hole) }
    }
}
