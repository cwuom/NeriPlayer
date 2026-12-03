@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.lifecycle

import android.app.Application
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.data.local.storage.source.PlaybackMediaCacheStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PlaybackMediaCacheWarmupTest {
    @get:Rule val temporary = TemporaryFolder()
    private val queued = ArrayDeque<Runnable>()
    private val warmupScope = CoroutineScope(SupervisorJob() + Executor { queued.addLast(it) }.asCoroutineDispatcher())

    @Test
    fun `initialization leaves storage migration and cache opening to the warmup scope`() = withLegacyStore { storage, provider ->
        val owner = PlayerManager.engine.installPlaybackMediaCacheOwner(storage, provider, -1L, warmupScope)

        assertSame(owner, PlayerManager.playbackMediaCacheOwner)
        assertNull(PlayerManager.cache)
        assertNull(owner.activeDirectory)
        assertTrue(storage.legacyDirectory.isDirectory)
        assertFalse(storage.primaryDirectory.exists())
        assertFalse(SimpleCache.isCacheFolderLocked(storage.legacyDirectory))

        runQueuedWarmup()

        assertEquals(storage.primaryDirectory, owner.activeDirectory)
        assertFalse(storage.legacyDirectory.exists())
        assertEquals(setOf(KEY), PlayerManager.cache!!.keys)
    }

    @Test
    fun `cache readers wait for an unfinished warmup instead of reporting no cache`() = withLegacyStore { storage, provider ->
        PlayerManager.engine.installPlaybackMediaCacheOwner(storage, provider, -1L, warmupScope)

        val cache = runBlocking { PlayerManager.engine.awaitPlaybackMediaCache() }

        assertSame(PlayerManager.cache, cache)
        assertEquals(setOf(KEY), cache!!.keys)
        runQueuedWarmup()
        assertSame(cache, PlayerManager.cache)
    }

    @Test
    fun `disabled caching keeps the stored audio closed for warmup and readers`() = withLegacyStore { storage, provider ->
        val owner = PlayerManager.engine.installPlaybackMediaCacheOwner(storage, provider, 0L, warmupScope)

        runQueuedWarmup()

        assertNull(runBlocking { PlayerManager.engine.awaitPlaybackMediaCache() })
        assertNull(owner.activeDirectory)
        assertTrue(storage.legacyDirectory.isDirectory)
    }

    @Test
    fun `warmup that runs after release leaves no reference to a closed cache`() = withLegacyStore { storage, provider ->
        val owner = PlayerManager.engine.installPlaybackMediaCacheOwner(storage, provider, -1L, warmupScope)

        PlayerManager.engine.releaseMediaCache()
        runQueuedWarmup()

        assertNull(PlayerManager.cache)
        assertNull(PlayerManager.playbackMediaCacheOwner)
        assertNull(owner.acquireCache())
        assertNull(runBlocking { PlayerManager.engine.awaitPlaybackMediaCache() })
        assertTrue(storage.legacyDirectory.isDirectory)
    }

    @Test
    fun `retained stored audio is imported once an unknown cache limit becomes writable`() = withLegacyStore { storage, provider ->
        // Robolectric 默认报告 0 可用空间，缓存会一直不可写，导入就测不到
        ShadowStatFs.registerStats(temporary.root, 1_000_000, 900_000, 800_000)
        File(storage.retainedLegacyRoot, "archived").mkdirs()
        val migrationScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher())
        val engine = PlayerEngineHandles(mediaCacheMigrationScope = { migrationScope })
        val owner = engine.installPlaybackMediaCacheOwner(storage, provider, null, warmupScope)
        try {
            runQueuedWarmup()
            assertNotNull("the cache opens read-only while the limit is unknown", engine.cache)
            assertNull("a read-only cache must not start the import", engine.mediaCacheMigrationJob)

            owner.updateMaxCacheSize(-1L)

            assertNotNull("the import starts once the limit is known", engine.mediaCacheMigrationJob)
        } finally {
            engine.releaseMediaCache()
            migrationScope.cancel()
        }
    }

    private fun runQueuedWarmup() {
        assertTrue("warmup must be dispatched to its scope", queued.isNotEmpty())
        while (queued.isNotEmpty()) queued.removeFirst().run()
    }

    private fun withLegacyStore(block: (PlaybackMediaCacheStorage, StandaloneDatabaseProvider) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val storage = PlaybackMediaCacheStorage(temporary.newFolder("files"), temporary.newFolder("cache"))
        val provider = StandaloneDatabaseProvider(context)
        writeLegacyResource(storage.legacyDirectory, provider)
        val previousCache = PlayerManager.cache
        val previousOwner = PlayerManager.playbackMediaCacheOwner
        PlayerManager.engine.installForTest(cache = null, playbackMediaCacheOwner = null)
        try {
            block(storage, provider)
        } finally {
            PlayerManager.engine.releaseMediaCache()
            warmupScope.cancel()
            PlayerManager.engine.installForTest(cache = previousCache, playbackMediaCacheOwner = previousOwner)
        }
    }

    private fun writeLegacyResource(directory: File, provider: StandaloneDatabaseProvider) {
        val cache = SimpleCache(directory, NoOpCacheEvictor(), provider)
        try {
            val hole = requireNotNull(cache.startReadWrite(KEY, 0L, PAYLOAD.size.toLong()))
            try {
                val file = cache.startFile(KEY, 0L, PAYLOAD.size.toLong())
                file.writeBytes(PAYLOAD)
                cache.commitFile(file, PAYLOAD.size.toLong())
            } finally {
                cache.releaseHoleSpan(hole)
            }
        } finally {
            cache.release()
        }
    }

    private companion object {
        const val KEY = "legacy-audio"
        val PAYLOAD = ByteArray(32) { it.toByte() }
    }
}
