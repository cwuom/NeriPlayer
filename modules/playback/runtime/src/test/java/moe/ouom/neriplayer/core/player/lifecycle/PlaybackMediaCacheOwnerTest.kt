@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.lifecycle

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.database.VersionTable
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.url.cachedPlaybackDescriptorFromAudioInfo
import moe.ouom.neriplayer.core.player.url.writeCachedPlaybackDescriptor
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PlaybackMediaCacheOwnerTest {
    @get:Rule val temporary = TemporaryFolder()
    private val payload = ByteArray(32) { it.toByte() }
    private val opens = AtomicInteger()

    @Test
    fun `raising a live limit to unlimited keeps all later cached resources`() = withStore { directory, provider ->
        val owner = PlaybackMediaCacheOwner(lazyOf(directory), provider, 32L)
        try {
            read(owner, "one")
            owner.updateMaxCacheSize(-1L)
            read(owner, "two")
            read(owner, "three")

            assertEquals(96L, owner.acquireCache()!!.cacheSpace)
            assertEquals(setOf("one", "two", "three"), owner.acquireCache()!!.keys)
        } finally {
            owner.close()
        }
    }

    @Test
    fun `a known smaller limit trims an existing store as soon as it opens`() = withStore { directory, provider ->
        fillStore(directory, provider, "one", "two", "three")
        val owner = PlaybackMediaCacheOwner(lazyOf(directory), provider, 32L)
        try {
            assertEquals(32L, owner.acquireCache()!!.cacheSpace)
        } finally {
            owner.close()
        }
    }

    @Test
    fun `an unknown limit keeps an oversized store read only until the real limit arrives`() = withStore { directory, provider ->
        fillStore(directory, provider, "one", "two", "three")
        val owner = PlaybackMediaCacheOwner(lazyOf(directory), provider, null)
        try {
            assertEquals(96L, owner.acquireCache()!!.cacheSpace)
            assertFalse(owner.canWriteCache)
            read(owner, "one")
            read(owner, "four")
            assertEquals(4, opens.get())
            assertEquals(setOf("one", "two", "three"), owner.acquireCache()!!.keys)

            owner.updateMaxCacheSize(-1L)
            assertTrue(owner.canWriteCache)
            assertEquals(96L, owner.acquireCache()!!.cacheSpace)
            owner.updateMaxCacheSize(32L)
            assertEquals(32L, owner.acquireCache()!!.cacheSpace)
        } finally {
            owner.close()
        }
    }

    @Test
    fun `work skipped while the limit was unknown resumes once it becomes known`() = withStore { directory, provider ->
        val writable = mutableListOf<SimpleCache>()
        val owner = PlaybackMediaCacheOwner(lazyOf(directory), provider, null, onCacheWritable = { writable += it as SimpleCache })
        try {
            val cache = owner.acquireCache()
            assertTrue(writable.isEmpty())

            owner.updateMaxCacheSize(-1L)
            owner.updateMaxCacheSize(64L)

            assertEquals(listOf(cache), writable)
        } finally {
            owner.close()
        }
    }

    @Test
    fun `a limit known from the start never reports a late writable transition`() = withStore { directory, provider ->
        var calls = 0
        val owner = PlaybackMediaCacheOwner(lazyOf(directory), provider, 64L, onCacheWritable = { calls++ })
        try {
            owner.acquireCache()
            owner.updateMaxCacheSize(-1L)
            assertEquals(0, calls)
        } finally {
            owner.close()
        }
    }

    @Test
    fun `an unknown limit that turns out disabled stays read only`() = withStore { directory, provider ->
        var calls = 0
        val owner = PlaybackMediaCacheOwner(lazyOf(directory), provider, null, onCacheWritable = { calls++ })
        try {
            owner.acquireCache()
            owner.updateMaxCacheSize(0L)
            assertEquals(0, calls)
            assertFalse(owner.canWriteCache)
        } finally {
            owner.close()
        }
    }

    @Test
    fun `a storage preparation failure is retried later instead of failing playback`() = withStore { directory, provider ->
        var now = 0L
        var attempts = 0
        val owner = PlaybackMediaCacheOwner(lazy {
            attempts++
            if (attempts == 1) throw java.io.IOException("storage busy")
            directory
        }, provider, -1L, nowMs = { now })
        try {
            assertNull(owner.acquireCache())
            assertNull(owner.activeDirectory)
            now = 30_000L
            assertNotNull(owner.acquireCache())
            assertEquals(directory, owner.activeDirectory)
            assertEquals(2, attempts)
        } finally {
            owner.close()
        }
    }

    @Test
    fun `lowering the live limit evicts least recently read resources`() = withStore { directory, provider ->
        val owner = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        try {
            read(owner, "one")
            read(owner, "two")
            read(owner, "one")
            owner.updateMaxCacheSize(32L)

            assertEquals(setOf("one"), owner.acquireCache()!!.keys)
            assertEquals(32L, owner.acquireCache()!!.cacheSpace)
        } finally {
            owner.close()
        }
    }

    @Test
    fun `disabling caching preserves existing bytes and reenable reuses them`() = withStore { directory, provider ->
        val owner = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        try {
            read(owner, "one")
            owner.updateMaxCacheSize(0L)
            read(owner, "one")
            read(owner, "two")
            assertEquals(32L, owner.acquireCache()!!.cacheSpace)
            owner.updateMaxCacheSize(-1L)
            read(owner, "one")

            assertEquals(3, opens.get())
        } finally {
            owner.close()
        }
    }

    @Test
    fun `a disabled or unknown limit keeps audio that a cleanup already picked`() = withStore { directory, provider ->
        fillStore(directory, provider, "one", "two")
        val owner = PlaybackMediaCacheOwner(lazyOf(directory), provider, null)
        try {
            val cache = owner.acquireCache()!!
            assertFalse(owner.removeWhileEnabled(cache, "one"))
            owner.updateMaxCacheSize(0L)
            assertFalse(owner.removeWhileEnabled(cache, "one"))
            assertEquals(setOf("one", "two"), cache.keys)

            owner.updateMaxCacheSize(-1L)
            assertTrue(owner.removeWhileEnabled(cache, "one"))
            assertEquals(setOf("two"), cache.keys)
        } finally {
            owner.close()
        }
    }

    @Test
    fun `a cleanup never waits while the limit is being changed`() = withStore { directory, provider ->
        fillStore(directory, provider, "one")
        val changing = CountDownLatch(1)
        val finishChange = CountDownLatch(1)
        val owner = PlaybackMediaCacheOwner(lazyOf(directory), provider, null, onCacheWritable = {
            changing.countDown()
            finishChange.await(10, TimeUnit.SECONDS)
        })
        val executor = Executors.newSingleThreadExecutor()
        try {
            val cache = owner.acquireCache()!!
            val change = executor.submit { owner.updateMaxCacheSize(-1L) }
            assertTrue(changing.await(10, TimeUnit.SECONDS))

            assertFalse(owner.removeWhileEnabled(cache, "one"))
            assertEquals(setOf("one"), cache.keys)

            finishChange.countDown()
            change.get(10, TimeUnit.SECONDS)
            assertTrue(owner.removeWhileEnabled(cache, "one"))
        } finally {
            finishChange.countDown()
            executor.shutdownNow()
            owner.close()
        }
    }

    @Test
    fun `closing while the store is still opening returns without waiting for the open`() = withStore { directory, provider ->
        val openStarted = CountDownLatch(1)
        val finishOpen = CountDownLatch(1)
        val owner = PlaybackMediaCacheOwner(
            lazy {
                openStarted.countDown()
                finishOpen.await(5, TimeUnit.SECONDS)
                directory
            },
            provider,
            -1L
        )
        val opener = Executors.newSingleThreadExecutor()
        try {
            val opened = opener.submit<Any?> { owner.acquireCache() }
            assertTrue(openStarted.await(5, TimeUnit.SECONDS))

            val startedAt = System.nanoTime()
            owner.close()
            val waitedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
            assertTrue("close waited ${waitedMs}ms for a slow open", waitedMs < 1_500L)
            assertNull("a closed owner hands out no cache", owner.acquireCache())

            finishOpen.countDown()
            opened.get(5, TimeUnit.SECONDS)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (SimpleCache.isCacheFolderLocked(directory) && System.nanoTime() < deadline) {
                Thread.sleep(10)
            }
            assertFalse("the store is released once the open finishes", SimpleCache.isCacheFolderLocked(directory))
        } finally {
            finishOpen.countDown()
            opener.shutdownNow()
        }
    }

    @Test
    fun `a replacement owner waits for a deferred release instead of backing off`() = withStore { directory, provider ->
        val firstOpened = CountDownLatch(1)
        val finishFirstOpen = CountDownLatch(1)
        val first = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L, onCacheOpened = {
            firstOpened.countDown()
            finishFirstOpen.await(5, TimeUnit.SECONDS)
        })
        // 时钟不前进：一旦把交接记成失败，退避永远不会到期
        val second = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L, nowMs = { 0L })
        val workers = Executors.newFixedThreadPool(2)
        try {
            workers.submit<Any?> { first.acquireCache() }
            assertTrue(firstOpened.await(5, TimeUnit.SECONDS))
            first.close()
            val replacement = workers.submit<Any?> { second.acquireCache() }
            Thread.sleep(100)
            assertFalse("the replacement waits for the old store", replacement.isDone)

            finishFirstOpen.countDown()

            assertNotNull(replacement.get(5, TimeUnit.SECONDS))
            read(second, "one")
            assertNotNull(second.acquireCache()!!.keys.singleOrNull { it == "one" })
        } finally {
            finishFirstOpen.countDown()
            second.close()
            workers.shutdownNow()
        }
    }

    @Test
    fun `a locked cache is retried after release without deleting its data`() = withStore { directory, provider ->
        var now = 0L
        val first = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        read(first, "one")
        val second = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L, nowMs = { now })
        try {
            assertNull(second.acquireCache())
            first.close()
            now = 30_000L
            assertNotNull(second.acquireCache())
            read(second, "one")
            assertEquals(1, opens.get())
        } finally {
            first.close()
            second.close()
        }
    }

    @Test
    fun `initialization failure preserves the original and uses a durable recovery store`() = withStore { directory, provider ->
        assertTrue(directory.delete())
        directory.writeText("original data that cannot be opened as a cache")
        val owner = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        try {
            read(owner, "one")
            read(owner, "one")
            assertEquals("original data that cannot be opened as a cache", directory.readText())
            assertEquals(32L, owner.acquireCache()!!.cacheSpace)
            assertEquals(1, opens.get())
        } finally {
            owner.close()
        }
        val reopened = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        try {
            read(reopened, "one")
            assertEquals(1, opens.get())
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `persistent identity restores a missing uid before opening cached spans`() = withStore { directory, provider ->
        val owner = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        read(owner, "one")
        owner.close()
        val uid = directory.listFiles().orEmpty().single { it.name.endsWith(".uid") }
        assertTrue(uid.delete())

        val reopened = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        try {
            read(reopened, "one")
            assertEquals(32L, reopened.acquireCache()!!.cacheSpace)
            assertEquals(1, opens.get())
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `closing the owner prevents reinitialization`() = withStore { directory, provider ->
        val owner = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        assertNotNull(owner.acquireCache())
        owner.close()
        assertNull(owner.acquireCache())
        assertTrue(!SimpleCache.isCacheFolderLocked(directory))
    }

    @Test
    fun `missing content index preserves original spans instead of orphan deletion`() = withStore { directory, provider ->
        val first = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        read(first, "one")
        val uid = first.acquireCache()!!.uid.toString(16)
        first.close()
        val spans = directory.walkTopDown().filter { it.name.endsWith(".exo") }.toList()
        assertTrue(spans.isNotEmpty())
        VersionTable.removeVersion(provider.writableDatabase, VersionTable.FEATURE_CACHE_CONTENT_METADATA, uid)

        val second = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        try {
            read(second, "new")
            assertTrue(spans.all { it.isFile && it.length() == 32L })
        } finally {
            second.close()
        }
    }

    @Test
    fun `file length index is rebuilt from retained audio instead of deleting it`() = withStore { directory, provider ->
        val first = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        read(first, "one")
        val uid = first.acquireCache()!!.uid.toString(16)
        first.close()
        provider.writableDatabase.execSQL("UPDATE ExoPlayerCacheFileMetadata$uid SET length=0")
        val spans = directory.walkTopDown().filter { it.name.endsWith(".exo") }.toList()
        val second = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        try {
            read(second, "one")
            assertEquals(1, opens.get())
            assertTrue(spans.all { it.isFile && it.length() == 32L })
        } finally {
            second.close()
        }
    }

    @Test
    fun `an empty uncommitted span does not hide otherwise reusable audio`() = withStore { directory, provider ->
        val first = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        read(first, "one")
        first.close()
        File(directory, "2147483646.0.1.v3.exo").writeBytes(byteArrayOf())
        val second = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        try {
            read(second, "one")
            assertEquals(1, opens.get())
            assertEquals(32L, second.acquireCache()!!.cacheSpace)
        } finally {
            second.close()
        }
    }

    @Test
    fun `low disk space keeps cached playback and bypasses new writes until space recovers`() = withStore { directory, provider ->
        val first = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        read(first, "one")
        first.close()
        var available = 0L
        val second = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L, availableCacheBytes = { available })
        try {
            read(second, "one")
            read(second, "two")
            read(second, "two")
            assertEquals(3, opens.get())
            assertEquals(32L, second.acquireCache()!!.cacheSpace)
            available = Long.MAX_VALUE
            read(second, "two")
            read(second, "two")
            assertEquals(4, opens.get())
            assertEquals(64L, second.acquireCache()!!.cacheSpace)
        } finally {
            second.close()
        }
    }

    @Test
    fun `reenabling an initially disabled store publishes cache before URL resolution`() = withStore { directory, provider ->
        val first = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        read(first, "one")
        first.close()
        var published: androidx.media3.datasource.cache.Cache? = null
        val second = PlaybackMediaCacheOwner(lazyOf(directory), provider, 0L, onCacheOpened = { published = it })
        try {
            second.updateMaxCacheSize(-1L)
            assertNotNull(published)
            assertEquals(32L, published!!.cacheSpace)
        } finally {
            second.close()
        }
    }

    @Test
    fun `an already resolved offline URI never reaches HTTP after disabling cache`() = withStore { directory, provider ->
        val owner = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        try {
            read(owner, "one")
            owner.updateMaxCacheSize(0L)
            read(owner, "one", "http://offline.cache/one")
            assertEquals(1, opens.get())
            assertEquals(32L, owner.acquireCache()!!.cacheSpace)
        } finally {
            owner.close()
        }
    }

    @Test
    fun `disabled cache resolution does not return a synthetic offline URI`() = withStore { directory, provider ->
        val owner = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        val previousApplication = PlayerManager.engine.applicationForTest
        val previousCache = PlayerManager.cache
        val previousOwner = PlayerManager.playbackMediaCacheOwner
        try {
            read(owner, "one")
            val cache = owner.acquireCache()!!
            cache.writeCachedPlaybackDescriptor("one", cachedPlaybackDescriptorFromAudioInfo(
                PlaybackAudioInfo(PlaybackAudioSource.NETEASE, qualityKey = "exhigh", mimeType = "audio/mpeg"), 32L))
            PlayerManager.engine.installForTest(
                application = ApplicationProvider.getApplicationContext(),
                cache = cache,
                playbackMediaCacheOwner = owner
            )
            owner.updateMaxCacheSize(0L)
            val song = SongItem(1L, "song", "artist", "album", 0, 1000L, null)

            assertNull(runBlocking { PlayerManager.playbackUrlCache.tryReadVerifiedOfflineCacheResult("one", song) })
            assertEquals(32L, cache.cacheSpace)
        } finally {
            PlayerManager.engine.installForTest(
                cache = previousCache,
                playbackMediaCacheOwner = previousOwner,
                application = previousApplication
            )
            owner.close()
        }
    }

    @Test
    fun `a radio stream without an end is played but never fills the cache`() = withStore { directory, provider ->
        val owner = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        val endless = object : BaseDataSource(true) {
            private var uri: Uri? = null
            override fun open(dataSpec: DataSpec): Long { uri = dataSpec.uri; return C.LENGTH_UNSET.toLong() }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = length
            override fun getUri(): Uri? = uri
            override fun close() = Unit
        }
        val source = owner.createDataSourceFactory({ endless }, FileDataSource.Factory()).createDataSource()
        try {
            // 播放器打开音频流时固定带这个标记
            source.open(DataSpec.Builder().setUri("https://radio.test/live").setKey("subsonic:radio")
                .setFlags(DataSpec.FLAG_DONT_CACHE_IF_LENGTH_UNKNOWN).build())
            val buffer = ByteArray(1024)
            repeat(100) { assertEquals(buffer.size, source.read(buffer, 0, buffer.size)) }
        } finally {
            source.close()
        }
        assertEquals(0L, owner.acquireCache()!!.cacheSpace)
        owner.close()
    }

    private fun read(owner: PlaybackMediaCacheOwner, key: String, url: String = "https://example.com/$key") {
        val factory = owner.createDataSourceFactory(DataSource.Factory {
            val upstream = ByteArrayDataSource(payload)
            object : DataSource by upstream {
                override fun open(dataSpec: DataSpec): Long {
                    opens.incrementAndGet()
                    return upstream.open(dataSpec)
                }
            }
        }, FileDataSource.Factory())
        val source = factory.createDataSource()
        val output = ByteArrayOutputStream()
        try {
            source.open(DataSpec.Builder().setUri(url).setKey(key).build())
            val buffer = ByteArray(16)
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

    private fun fillStore(directory: File, provider: StandaloneDatabaseProvider, vararg keys: String) {
        val owner = PlaybackMediaCacheOwner(lazyOf(directory), provider, -1L)
        try {
            keys.forEach { read(owner, it) }
            assertEquals(32L * keys.size, owner.acquireCache()!!.cacheSpace)
        } finally {
            owner.close()
        }
    }

    private fun withStore(action: (File, StandaloneDatabaseProvider) -> Unit) {
        val directory = File(temporary.newFolder(), "media_cache").apply { mkdirs() }
        ShadowStatFs.registerStats(directory.parentFile, 1_000_000, 500_000, 500_000)
        val provider = StandaloneDatabaseProvider(ApplicationProvider.getApplicationContext<Context>())
        try {
            action(directory, provider)
        } finally {
            provider.close()
            ShadowStatFs.unregisterStats(directory.parentFile)
        }
    }
}
