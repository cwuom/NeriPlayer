@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.lifecycle

import android.app.Application
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.url.cachedPlaybackDescriptorFromAudioInfo
import moe.ouom.neriplayer.core.player.url.writeCachedPlaybackDescriptor
import moe.ouom.neriplayer.data.local.storage.source.PlaybackMediaCacheStorage
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class StoredAudioCachesTest {
    @Test
    fun `disabling caching stops retained imports before the next resource`() = withMigrationCaches(-1L) { storage, owner, primary, retained ->
        val payload = byteArrayOf(1, 2, 3, 4)
        store(retained, "retained-one", payload)
        store(retained, "retained-two", payload)
        val firstKey = retained.keys.first()
        val originals = retained.keys.flatMap { retained.getCachedSpans(it) }.map { requireNotNull(it.file) }
        primary.addListener(firstKey, object : Cache.Listener {
            override fun onSpanAdded(cache: Cache, span: CacheSpan) {
                owner.updateMaxCacheSize(0L)
            }

            override fun onSpanRemoved(cache: Cache, span: CacheSpan) = Unit
            override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) = Unit
        })

        retained.release()
        migrateRetainedPlaybackCaches(owner, storage)
        mediaCacheMigrationJob?.join()

        assertEquals(0L, owner.maxCacheSize)
        assertArrayEquals(payload, bytes(primary, firstKey))
        assertEquals(4L, primary.cacheSpace)
        // 搬进新库的不再占两份空间，没轮到的原样留着
        assertFalse(originals.first().exists())
        assertArrayEquals(payload, originals.last().readBytes())
    }

    @Test
    fun `an oversized retained resource cannot evict reusable primary audio`() = withMigrationCaches(4L) { storage, owner, primary, retained ->
        val existing = byteArrayOf(1, 2, 3, 4)
        val oversized = byteArrayOf(5, 6, 7, 8, 9, 10, 11, 12)
        store(primary, "existing", existing)
        store(retained, "oversized", oversized)
        val original = requireNotNull(retained.getCachedSpans("oversized").single().file)

        retained.release()
        migrateRetainedPlaybackCaches(owner, storage)
        mediaCacheMigrationJob?.join()

        assertArrayEquals(existing, bytes(primary, "existing"))
        assertEquals(4L, primary.cacheSpace)
        assertTrue(primary.getCachedSpans("oversized").isEmpty())
        assertArrayEquals(oversized, original.readBytes())
    }

    @Test
    fun `a replaced cache owner stops retained imports before the next resource`() = withMigrationCaches(-1L) { storage, owner, primary, retained ->
        importStopsAfterFirstResource(storage, owner, primary, retained) {
            installForTest(playbackMediaCacheOwner = null)
        }
    }

    @Test
    fun `a detached primary cache stops retained imports before the next resource`() = withMigrationCaches(-1L) { storage, owner, primary, retained ->
        importStopsAfterFirstResource(storage, owner, primary, retained) {
            installForTest(cache = null)
        }
    }

    private suspend fun PlayerEngineHandles.importStopsAfterFirstResource(
        storage: PlaybackMediaCacheStorage,
        owner: PlaybackMediaCacheOwner,
        primary: Cache,
        retained: SimpleCache,
        detach: PlayerEngineHandles.() -> Unit
    ) {
        val payload = byteArrayOf(1, 2, 3, 4)
        store(retained, "retained-one", payload)
        store(retained, "retained-two", payload)
        val keys = retained.keys.toList()
        var detached = false
        keys.forEach { key ->
            primary.addListener(key, object : Cache.Listener {
                override fun onSpanAdded(cache: Cache, span: CacheSpan) {
                    if (!detached) {
                        detached = true
                        detach()
                    }
                }

                override fun onSpanRemoved(cache: Cache, span: CacheSpan) = Unit
                override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) = Unit
            })
        }

        retained.release()
        migrateRetainedPlaybackCaches(owner, storage)
        mediaCacheMigrationJob?.join()

        assertTrue("import never reached the primary cache", detached)
        assertEquals("imported keys=${primary.keys}", 4L, primary.cacheSpace)
        assertEquals(1, keys.count { primary.getCachedSpans(it).isNotEmpty() })
    }

    @Test
    fun `explicit audio cleanup reaches persistent legacy and recovery stores`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val storage = PlaybackMediaCacheStorage(context.filesDir, context.cacheDir)
        val directories = listOf(storage.primaryDirectory, storage.legacyDirectory,
            File(storage.retainedLegacyRoot, "archived"), storage.recoveryDirectory)
        val provider = StandaloneDatabaseProvider(context)
        for (directory in directories) {
            val cache = SimpleCache(directory, NoOpCacheEvictor(), provider)
            try {
                val hole = cache.startReadWrite("track", 0L, 4L)
                try {
                    val span = cache.startFile("track", 0L, 4L)
                    span.writeBytes(byteArrayOf(1, 2, 3, 4))
                    cache.commitFile(span, 4L)
                } finally {
                    cache.releaseHoleSpan(hole)
                }
            } finally {
                cache.release()
            }
        }
        val active = SimpleCache(storage.primaryDirectory, NoOpCacheEvictor(), provider)
        try {
            var bytes = 0L
            val complete = withStoredAudioCaches(context, active, storage.primaryDirectory) { cache ->
                bytes += cache.cacheSpace
                cache.keys.toList().forEach(cache::removeResource)
            }
            assertTrue(complete)
            assertEquals(16L, bytes)
            assertEquals(0L, active.cacheSpace)
            assertTrue(withStoredAudioCaches(context, active, storage.primaryDirectory) { cache ->
                assertEquals(0L, cache.cacheSpace)
            })
        } finally {
            active.release()
            provider.close()
        }
    }

    @Test
    fun `unknown retained identity stays untouched and reports incomplete cleanup`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val storage = PlaybackMediaCacheStorage(context.filesDir, context.cacheDir)
        val unknown = File(storage.retainedLegacyRoot, "unknown").apply { mkdirs() }
        val audio = File(unknown, "1.0.0.v3.exo").apply { writeText("preserve me") }

        assertFalse(withStoredAudioCaches(context, null, null) { cache ->
            cache.keys.toList().forEach(cache::removeResource)
        })
        assertEquals("preserve me", audio.readText())
    }

    @Test
    fun `cleanup never follows a symlink at the retained root`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val storage = PlaybackMediaCacheStorage(context.filesDir, context.cacheDir)
        val external = File(context.filesDir, "unrelated/archive").apply { mkdirs() }
        val provider = StandaloneDatabaseProvider(context)
        val cache = SimpleCache(external, NoOpCacheEvictor(), provider)
        val audio: File
        try {
            val hole = cache.startReadWrite("track", 0L, 4L)
            try {
                audio = cache.startFile("track", 0L, 4L)
                audio.writeBytes(byteArrayOf(1, 2, 3, 4))
                cache.commitFile(audio, 4L)
            } finally {
                cache.releaseHoleSpan(hole)
            }
        } finally {
            cache.release()
            provider.close()
        }
        Files.createSymbolicLink(
            storage.retainedLegacyRoot.toPath(),
            requireNotNull(external.parentFile).toPath()
        )

        assertFalse(withStoredAudioCaches(context, null, null) { stored ->
            stored.keys.toList().forEach(stored::removeResource)
        })
        assertTrue(audio.isFile)
        assertEquals(4L, audio.length())
    }

    private fun withMigrationCaches(
        limit: Long,
        block: suspend PlayerEngineHandles.(PlaybackMediaCacheStorage, PlaybackMediaCacheOwner, Cache, SimpleCache) -> Unit
    ) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val storage = PlaybackMediaCacheStorage(context.filesDir, context.cacheDir)
        val provider = StandaloneDatabaseProvider(context)
        val owner = PlaybackMediaCacheOwner(lazyOf(storage.primaryDirectory), provider, limit, availableCacheBytes = { Long.MAX_VALUE })
        val retained = SimpleCache(storage.legacyDirectory, NoOpCacheEvictor(), provider)
        val primary = requireNotNull(owner.acquireCache())
        retained.checkInitialization()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = PlayerEngineHandles(mediaCacheMigrationScope = { scope })
        try {
            engine.installForTest(application = context, cache = primary, playbackMediaCacheOwner = owner)
            engine.block(storage, owner, primary, retained)
        } finally {
            engine.mediaCacheMigrationJob?.cancelAndJoin()
            scope.cancel()
            retained.release()
            owner.close()
        }
    }

    private fun store(cache: Cache, key: String, payload: ByteArray) {
        cache.applyContentMetadataMutations(key, ContentMetadataMutations().set(ContentMetadata.KEY_CONTENT_LENGTH, payload.size.toLong()))
        cache.writeCachedPlaybackDescriptor(key, cachedPlaybackDescriptorFromAudioInfo(
            PlaybackAudioInfo(PlaybackAudioSource.NETEASE, qualityKey = "lossless", mimeType = "audio/flac"), payload.size.toLong()))
        val hole = cache.startReadWrite(key, 0L, payload.size.toLong())
        try {
            val file = cache.startFile(key, 0L, payload.size.toLong())
            file.writeBytes(payload)
            cache.commitFile(file, payload.size.toLong())
        } finally {
            cache.releaseHoleSpan(hole)
        }
    }

    private fun bytes(cache: Cache, key: String): ByteArray = cache.getCachedSpans(key)
        .fold(ByteArray(0)) { data, span -> data + requireNotNull(span.file).readBytes() }
}
