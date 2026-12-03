@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.lifecycle

import android.content.Context
import androidx.media3.common.C
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import moe.ouom.neriplayer.core.player.engine.datasource.PlaybackCacheKeyFactory
import moe.ouom.neriplayer.data.local.storage.source.PlaybackMediaCacheStorage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class LegacyPlaybackCacheUpgradeTest {
    @get:Rule val temporary = TemporaryFolder()
    private val originalBytes = ByteArray(32) { it.toByte() }
    private val networkBytes = ByteArray(32) { (it + 64).toByte() }

    @Test
    fun `renamed legacy URL cache serves original and refreshed signatures without copying spans`() = withLegacyCache(originalUrl) { owner ->
        val cache = requireNotNull(owner.acquireCache())
        val originalFiles = cache.getCachedSpans(originalUrl).map { requireNotNull(it.file) }.toSet()
        val opens = AtomicInteger()
        val source = owner.createDataSourceFactory(upstream(networkBytes, opens), FileDataSource.Factory(), PlaybackCacheKeyFactory)
            .createDataSource()
        try {
            val same = read(source, originalUrl)
            assertEquals(0, opens.get())
            assertArrayEquals(originalBytes, same)
            val refreshed = read(source, refreshedUrl)
            assertEquals(0, opens.get())
            assertArrayEquals(originalBytes, refreshed)
            assertEquals(setOf(originalUrl), cache.keys)
            assertEquals(originalFiles, cache.getCachedSpans(originalUrl).map { requireNotNull(it.file) }.toSet())
        } finally {
            source.close()
        }
    }

    @Test
    fun `legacy aliases do not share different formats versions segments ranges or unknown fields`() = withLegacyCache(originalUrl) { owner ->
        val opens = AtomicInteger()
        val source = owner.createDataSourceFactory(upstream(networkBytes, opens), FileDataSource.Factory(), PlaybackCacheKeyFactory)
            .createDataSource()
        val distinct = listOf(
            refreshedUrl.replace("itag=140", "itag=251"),
            refreshedUrl.replace("lmt=123456", "lmt=123457"),
            refreshedUrl.replace("sq=4", "sq=5"),
            "$refreshedUrl&range=0-15",
            "$refreshedUrl&unknown_representation=another"
        )
        try {
            distinct.forEachIndexed { index, url ->
                val bytes = read(source, url)
                assertEquals(index + 1, opens.get())
                assertArrayEquals(networkBytes, bytes)
            }
        } finally {
            source.close()
        }
    }

    @Test
    fun `legacy alias selection follows current cached coverage after cleanup`() = withLegacyCache(originalUrl) { owner ->
        val cache = requireNotNull(owner.acquireCache())
        val canonical = PlaybackCacheKeyFactory.buildCacheKey(DataSpec.Builder().setUri(refreshedUrl).build())
        store(cache, canonical, originalBytes.copyOf(16), 32L)
        val opens = AtomicInteger()
        val source = owner.createDataSourceFactory(upstream(networkBytes, opens), FileDataSource.Factory(), PlaybackCacheKeyFactory)
            .createDataSource()
        try {
            assertArrayEquals(originalBytes, read(source, refreshedUrl))
            assertEquals(0, opens.get())
            cache.removeResource(originalUrl)
            cache.removeResource(canonical)
            val replacement = ByteArray(32) { (it + 32).toByte() }
            store(cache, canonical, replacement, 32L)

            assertArrayEquals(replacement, read(source, refreshedUrl.replace("sig=second", "sig=third")))
            assertEquals(0, opens.get())
            assertFalse(originalUrl in cache.keys)
        } finally {
            source.close()
        }
    }

    @Test
    fun `legacy URLs without a verifiable version only reuse the identical URL`() {
        val unknown = originalUrl.replace("&lmt=123456", "")
        withLegacyCache(unknown) { owner ->
            val opens = AtomicInteger()
            val source = owner.createDataSourceFactory(upstream(networkBytes, opens), FileDataSource.Factory(), PlaybackCacheKeyFactory)
                .createDataSource()
            try {
                assertArrayEquals(originalBytes, read(source, unknown))
                assertEquals(0, opens.get())
                assertArrayEquals(networkBytes, read(source, unknown.replace("sig=first", "sig=second")))
                assertEquals(1, opens.get())
            } finally {
                source.close()
            }
        }
    }

    private fun withLegacyCache(url: String, block: (PlaybackMediaCacheOwner) -> Unit) {
        val storage = PlaybackMediaCacheStorage(temporary.newFolder(), temporary.newFolder())
        val provider = StandaloneDatabaseProvider(ApplicationProvider.getApplicationContext<Context>())
        val legacy = SimpleCache(storage.legacyDirectory, NoOpCacheEvictor(), provider)
        val oldSource = CacheDataSource.Factory().setCache(legacy).setCacheKeyFactory(CacheKeyFactory.DEFAULT)
            .setUpstreamDataSourceFactory(upstream(originalBytes, AtomicInteger())).createDataSource()
        val uid: Long
        try {
            assertArrayEquals(originalBytes, read(oldSource, url))
            uid = legacy.uid
        } finally {
            oldSource.close()
            legacy.release()
        }
        prepareStoredMediaCacheIdentities(storage)
        val prepared = storage.prepare()
        assertEquals(storage.primaryDirectory, prepared.activeDirectory)
        assertFalse(storage.legacyDirectory.exists())
        val owner = PlaybackMediaCacheOwner(lazyOf(prepared.activeDirectory), provider, -1L, availableCacheBytes = { Long.MAX_VALUE })
        try {
            assertEquals(uid, requireNotNull(owner.acquireCache()).uid)
            block(owner)
        } finally {
            owner.close()
            provider.close()
        }
    }

    private fun upstream(bytes: ByteArray, opens: AtomicInteger): DataSource.Factory = DataSource.Factory {
        val source = ByteArrayDataSource(bytes)
        object : DataSource by source {
            override fun open(dataSpec: DataSpec): Long {
                opens.incrementAndGet()
                return source.open(dataSpec)
            }
        }
    }

    private fun store(cache: Cache, key: String, bytes: ByteArray, totalLength: Long) {
        cache.applyContentMetadataMutations(key, ContentMetadataMutations().set(ContentMetadata.KEY_CONTENT_LENGTH, totalLength))
        val hole = cache.startReadWrite(key, 0L, bytes.size.toLong())
        try {
            val file = cache.startFile(key, 0L, bytes.size.toLong())
            file.writeBytes(bytes)
            cache.commitFile(file, bytes.size.toLong())
        } finally {
            cache.releaseHoleSpan(hole)
        }
    }

    private fun read(source: DataSource, url: String): ByteArray {
        val output = ByteArrayOutputStream()
        try {
            source.open(DataSpec.Builder().setUri(url).build())
            val buffer = ByteArray(16)
            while (true) {
                val count = source.read(buffer, 0, buffer.size)
                if (count == C.RESULT_END_OF_INPUT) break
                output.write(buffer, 0, count)
            }
        } finally {
            source.close()
        }
        return output.toByteArray()
    }

    private val originalUrl = "https://rr1.googlevideo.com/videoplayback" +
        "?source=youtube&id=media&itag=140&lmt=123456&mime=audio%2Fmp4&sq=4&expire=100&sig=first"
    private val refreshedUrl = originalUrl.replace("rr1", "rr2").replace("expire=100", "expire=200")
        .replace("sig=first", "sig=second")
}
