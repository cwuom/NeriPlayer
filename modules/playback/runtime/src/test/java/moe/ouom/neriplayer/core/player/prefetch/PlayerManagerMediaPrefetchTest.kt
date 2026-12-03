@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.prefetch

import android.content.Context
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.engine.datasource.ConditionalHttpDataSourceFactory
import moe.ouom.neriplayer.core.player.engine.datasource.ScriptedHttpResponse
import moe.ouom.neriplayer.core.player.engine.datasource.ScriptedHttpServer
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.core.player.lifecycle.PlaybackMediaCacheOwner
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.data.traffic.TrafficStatsRepository
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PlayerManagerMediaPrefetchTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `disabled cache stops network prefetch even when an earlier cache instance is retained`() =
        withDisabledCache { _, server ->
            val bytes = PlayerManager.mediaPrefetcher.prefetchIntoPlayerCache(URL, KEY, 262_144L)

            assertEquals(0L, bytes)
            assertEquals(0, server.requests.size)
        }

    @Test
    fun `disabled cache also stops speculative reads from a retained cached prefix`() =
        withDisabledCache { cache, server ->
            val hole = requireNotNull(cache.startReadWrite(KEY, 0L, 262_144L))
            try {
                val file = cache.startFile(KEY, 0L, 262_144L)
                file.writeBytes(ByteArray(262_144))
                cache.commitFile(file, 262_144L)
            } finally {
                cache.releaseHoleSpan(hole)
            }

            assertEquals(0L, PlayerManager.mediaPrefetcher.prefetchIntoPlayerCache(URL, KEY, 262_144L))
            assertEquals(0, server.requests.size)
        }

    @Test
    fun `low disk space stops speculative network reads without deleting existing cache`() =
        withDisabledCache { _, server ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            val owner = PlaybackMediaCacheOwner(lazyOf(temporary.newFolder()), StandaloneDatabaseProvider(context),
                -1L, availableCacheBytes = { 0L })
            val previousOwner = PlayerManager.playbackMediaCacheOwner
            try {
                // 写入许可只对已打开的存储评估，先打开才能让断言落在磁盘余量上
                requireNotNull(owner.acquireCache())
                PlayerManager.engine.installForTest(playbackMediaCacheOwner = owner, currentCacheSize = -1L)
                assertEquals(0L, PlayerManager.mediaPrefetcher.prefetchIntoPlayerCache(URL, KEY, 262_144L))
                assertEquals(0, server.requests.size)
            } finally {
                PlayerManager.engine.installForTest(playbackMediaCacheOwner = previousOwner)
                owner.close()
            }
        }

    private fun withDisabledCache(block: suspend (SimpleCache, ScriptedHttpServer) -> Unit) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = StandaloneDatabaseProvider(context)
        val cache = SimpleCache(temporary.newFolder(), NoOpCacheEvictor(), provider)
        val manager = PlayerManager
        val previousCache = manager.cache
        val previousFactory = manager.conditionalHttpFactory
        val previousSize = manager.currentCacheSize
        val server = ScriptedHttpServer { ScriptedHttpResponse(body = ByteArray(262_144)) }
        val factory = mock(ConditionalHttpDataSourceFactory::class.java)
        val repositories = mock(PlayerRepositoryDependencies::class.java)
        `when`(factory.createDataSource()).thenAnswer { server.createDataSource() }
        `when`(repositories.trafficStatsRepo).thenReturn(mock(TrafficStatsRepository::class.java))
        try {
            PlayerTestEnvironment.install(repositories = repositories)
            manager.engine.installForTest(cache = cache, conditionalHttpFactory = factory, currentCacheSize = 0L)
            block(cache, server)
        } finally {
            manager.engine.installForTest(
                cache = previousCache,
                conditionalHttpFactory = previousFactory,
                currentCacheSize = previousSize
            )
            PlayerTestEnvironment.reset()
            cache.release()
            provider.close()
        }
    }

    private companion object {
        const val URL = "https://example.test/audio"
        const val KEY = "disabled-media-prefetch"
    }
}
