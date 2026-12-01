@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.lifecycle

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.media3.common.C
import androidx.media3.database.DatabaseProvider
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
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import moe.ouom.neriplayer.core.player.engine.datasource.CacheReadTrafficDataSource
import moe.ouom.neriplayer.core.player.engine.datasource.PlaybackCacheKeyFactory
import moe.ouom.neriplayer.core.player.url.cachedPlaybackDescriptorFromAudioInfo
import moe.ouom.neriplayer.core.player.url.readCachedPlaybackDescriptor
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

@RunWith(AndroidJUnit4::class)
class PlaybackMediaCachePersistenceTest {
    private val payload = ByteArray(300_000) { (it % 251).toByte() }

    @Test
    fun persistentCacheSurvivesOldCacheDirectoryRemovalAndReopen() = withOwnedStorage { storage, provider, oldCacheDir ->
        val opens = AtomicInteger()
        val cachedBytes = mutableListOf<Long>()
        val prepared = storage.prepare()
        assertEquals(storage.primaryDirectory, prepared.activeDirectory)
        val first = PlaybackMediaCacheOwner(lazyOf(prepared.activeDirectory), provider, -1L)
        val uid: Long
        try {
            read(first.createDataSourceFactory(upstream(opens), cacheRead(cachedBytes)).createDataSource(), KEY)
            val cache = requireNotNull(first.acquireCache())
            uid = cache.uid
            cache.writeCachedPlaybackDescriptor(KEY, descriptor())
            assertEquals(1, opens.get())
            assertTrue(cachedBytes.isEmpty())
        } finally {
            first.close()
        }

        File(oldCacheDir, "discardable.tmp").writeText("owned temporary data")
        assertTrue(oldCacheDir.deleteRecursively())
        assertTrue(storage.primaryDirectory.isDirectory)
        val reopened = PlaybackMediaCacheOwner(lazyOf(storage.prepare().activeDirectory), provider, -1L)
        try {
            read(reopened.createDataSourceFactory(upstream(opens), cacheRead(cachedBytes)).createDataSource(), KEY)

            val cache = requireNotNull(reopened.acquireCache())
            assertEquals(uid, cache.uid)
            assertEquals(descriptor(), cache.readCachedPlaybackDescriptor(KEY))
            assertEquals(1, opens.get())
            assertEquals(300_000L, cachedBytes.sum())
            assertTrue(cache.isCached(KEY, 0L, 300_000L))
        } finally {
            reopened.close()
        }
    }

    @Test
    fun wholeLegacyStoreRenamePreservesUidSpansAndPlaybackMetadata() = withOwnedStorage { storage, provider, _ ->
        val legacy = SimpleCache(storage.legacyDirectory, NoOpCacheEvictor(), provider)
        val uid: Long
        val metadata: ContentMetadata
        val spanNames: Set<String>
        try {
            legacy.checkInitialization()
            store(legacy, KEY)
            legacy.writeCachedPlaybackDescriptor(KEY, descriptor())
            legacy.applyContentMetadataMutations(
                KEY,
                ContentMetadataMutations().set("cache_persistence_probe", byteArrayOf(7, 9))
            )
            uid = legacy.uid
            metadata = legacy.getContentMetadata(KEY)
            spanNames = legacy.getCachedSpans(KEY).map { requireNotNull(it.file).name }.toSet()
        } finally {
            legacy.release()
        }

        val prepared = storage.prepare()
        assertFalse(prepared.migrationDeferred)
        assertEquals(storage.primaryDirectory, prepared.activeDirectory)
        assertFalse(storage.legacyDirectory.exists())
        val owner = PlaybackMediaCacheOwner(lazyOf(prepared.activeDirectory), provider, -1L)
        val opens = AtomicInteger()
        try {
            val cache = requireNotNull(owner.acquireCache())
            assertEquals(uid, cache.uid)
            assertEquals(metadata, cache.getContentMetadata(KEY))
            assertEquals(descriptor(), cache.readCachedPlaybackDescriptor(KEY))
            assertEquals(spanNames, cache.getCachedSpans(KEY).map { requireNotNull(it.file).name }.toSet())
            read(owner.createDataSourceFactory(upstream(opens), FileDataSource.Factory()).createDataSource(), KEY)
            assertEquals(0, opens.get())
        } finally {
            owner.close()
        }
    }

    @Test
    fun legacyYoutubeUrlKeysSurviveDirectoryUpgradeAndSignatureRefresh() = withOwnedStorage { storage, provider, _ ->
        val original = "https://rr1.googlevideo.com/videoplayback" +
            "?source=youtube&id=media&itag=140&lmt=123456&mime=audio%2Fmp4&sq=4&expire=100&sig=first"
        val refreshed = original.replace("rr1", "rr2").replace("expire=100", "expire=200")
            .replace("sig=first", "sig=second")
        val legacy = SimpleCache(storage.legacyDirectory, NoOpCacheEvictor(), provider)
        val oldSource = CacheDataSource.Factory().setCache(legacy).setCacheKeyFactory(CacheKeyFactory.DEFAULT)
            .setUpstreamDataSourceFactory(upstream(AtomicInteger())).createDataSource()
        val uid: Long
        try {
            read(oldSource, null, original)
            uid = legacy.uid
        } finally {
            oldSource.close()
            legacy.release()
        }

        prepareStoredMediaCacheIdentities(storage)
        val prepared = storage.prepare()
        assertEquals(storage.primaryDirectory, prepared.activeDirectory)
        assertFalse(storage.legacyDirectory.exists())
        val owner = PlaybackMediaCacheOwner(lazyOf(prepared.activeDirectory), provider, -1L)
        val opens = AtomicInteger()
        val source = owner.createDataSourceFactory(upstream(opens), FileDataSource.Factory(), PlaybackCacheKeyFactory)
            .createDataSource()
        try {
            read(source, null, original)
            assertEquals(0, opens.get())
            read(source, null, refreshed)
            assertEquals(0, opens.get())
            val cache = requireNotNull(owner.acquireCache())
            assertEquals(uid, cache.uid)
            assertEquals(setOf(original), cache.keys)
            read(source, null, refreshed.replace("itag=140", "itag=251"))
            assertEquals(1, opens.get())
        } finally {
            source.close()
            owner.close()
        }
    }

    @Test
    fun liveDisableAndUnlimitedReuseOneFactoryWithoutDiscardingCachedAudio() = withOwnedStorage { storage, provider, _ ->
        val owner = PlaybackMediaCacheOwner(lazyOf(storage.prepare().activeDirectory), provider, 300_000L)
        val opens = AtomicInteger()
        val source = owner.createDataSourceFactory(upstream(opens), FileDataSource.Factory()).createDataSource()
        try {
            read(source, KEY)
            val uid = requireNotNull(owner.acquireCache()).uid
            owner.updateMaxCacheSize(0L)
            read(source, KEY)
            read(source, SECOND_KEY)
            assertEquals(3, opens.get())
            assertEquals(300_000L, requireNotNull(owner.acquireCache()).cacheSpace)

            owner.updateMaxCacheSize(-1L)
            read(source, KEY)
            assertEquals(3, opens.get())
            read(source, SECOND_KEY)
            read(source, SECOND_KEY)

            val cache = requireNotNull(owner.acquireCache())
            assertEquals(uid, cache.uid)
            assertEquals(4, opens.get())
            assertEquals(600_000L, cache.cacheSpace)
            assertTrue(cache.isCached(KEY, 0L, 300_000L))
            assertTrue(cache.isCached(SECOND_KEY, 0L, 300_000L))
        } finally {
            source.close()
            owner.close()
        }
    }

    @Test
    fun youtubeSegmentsReuseRefreshedUrlsWithoutSharingDifferentSegmentsFormatsOrVersions() =
        withOwnedStorage { storage, provider, _ ->
            val owner = PlaybackMediaCacheOwner(lazyOf(storage.prepare().activeDirectory), provider, -1L)
            val opens = AtomicInteger()
            val source = owner.createDataSourceFactory(
                upstream(opens), FileDataSource.Factory(), PlaybackCacheKeyFactory
            ).createDataSource()
            val first = "https://rr1.googlevideo.com/videoplayback" +
                "?source=youtube&id=media&itag=140&lmt=123456&mime=audio%2Fmp4&sq=4&expire=100&sig=first"
            val refreshed = first.replace("rr1", "rr2").replace("expire=100", "expire=200")
                .replace("sig=first", "sig=second")
            try {
                read(source, null, first)
                assertEquals(1, opens.get())
                read(source, null, refreshed)
                assertEquals(1, opens.get())

                read(source, null, refreshed.replace("sq=4", "sq=5"))
                assertEquals(2, opens.get())
                read(source, null, refreshed.replace("itag=140", "itag=251"))
                assertEquals(3, opens.get())
                read(source, null, refreshed.replace("lmt=123456", "lmt=123457"))
                assertEquals(4, opens.get())
                assertEquals(4, requireNotNull(owner.acquireCache()).keys.size)
                read(source, null, refreshed)
                assertEquals(4, opens.get())
            } finally {
                source.close()
                owner.close()
            }
        }

    private fun upstream(opens: AtomicInteger): DataSource.Factory = DataSource.Factory {
        val source = ByteArrayDataSource(payload)
        object : DataSource by source {
            override fun open(dataSpec: DataSpec): Long {
                opens.incrementAndGet()
                return source.open(dataSpec)
            }
        }
    }

    private fun cacheRead(recorded: MutableList<Long>): DataSource.Factory = DataSource.Factory {
        CacheReadTrafficDataSource(FileDataSource.Factory().createDataSource(), recorded::add)
    }

    private fun read(source: DataSource, key: String?, url: String = "https://example.test/$key") {
        val output = ByteArrayOutputStream()
        try {
            val spec = DataSpec.Builder().setUri(url)
            if (key != null) spec.setKey(key)
            source.open(spec.build())
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = source.read(buffer, 0, buffer.size)
                if (count == C.RESULT_END_OF_INPUT) break
                output.write(buffer, 0, count)
            }
        } finally {
            source.close()
        }
        assertArrayEquals(payload, output.toByteArray())
    }

    private fun store(cache: Cache, key: String) {
        cache.applyContentMetadataMutations(
            key,
            ContentMetadataMutations().set(ContentMetadata.KEY_CONTENT_LENGTH, payload.size.toLong())
        )
        val hole = cache.startReadWrite(key, 0L, payload.size.toLong())
        try {
            val file = cache.startFile(key, 0L, payload.size.toLong())
            file.writeBytes(payload)
            cache.commitFile(file, payload.size.toLong())
        } finally {
            cache.releaseHoleSpan(hole)
        }
    }

    private fun descriptor() = cachedPlaybackDescriptorFromAudioInfo(
        audioInfo = PlaybackAudioInfo(PlaybackAudioSource.NETEASE, qualityKey = "lossless", mimeType = "audio/flac"),
        expectedContentLength = 300_000L,
        representationIdentity = "instrumented-audio-object"
    )

    private fun withOwnedStorage(action: (PlaybackMediaCacheStorage, DatabaseProvider, File) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "playback-cache-instrumented-${UUID.randomUUID()}"
        val files = File(context.filesDir, name).apply { check(mkdirs()) }
        val cache = File(context.cacheDir, name).apply { check(mkdirs()) }
        val database = SQLiteDatabase.openOrCreateDatabase(File(files, "media-index.db"), null)
        val provider = object : DatabaseProvider {
            override fun getReadableDatabase(): SQLiteDatabase = database
            override fun getWritableDatabase(): SQLiteDatabase = database
        }
        try {
            action(PlaybackMediaCacheStorage(files, cache), provider, cache)
        } finally {
            database.close()
            check(cache.deleteRecursively())
            check(files.deleteRecursively())
        }
    }

    private companion object {
        const val KEY = "netease-instrumented-lossless"
        const val SECOND_KEY = "netease-instrumented-second-lossless"
    }
}
