@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine.datasource

import android.content.Context
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.data.traffic.TrafficStatsRepository
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CacheReadTrafficDataSourceIntegrationTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `cache miss counts no cache bytes and replay reports actual cached reads before close`() = withCache { cache ->
        val payload = ByteArray(300_000) { (it % 251).toByte() }
        val recorded = mutableListOf<Long>()
        val factory = sourceFactory(cache, payload, recorded)
        val spec = DataSpec.Builder().setUri("https://example.test/audio")
            .setKey("song").setLength(300_000L).build()

        val first = factory.createDataSource()
        try {
            first.open(spec)
            assertArrayEquals(payload, first.readToEnd(64 * 1024))
        } finally {
            first.close()
        }
        assertTrue(recorded.isEmpty())
        assertTrue(cache.isCached("song", 0, 300_000L))

        val replay = factory.createDataSource()
        try {
            replay.open(spec)
            assertEquals(262_144, replay.read(ByteArray(262_144), 0, 262_144))
            assertEquals(listOf(262_144L), recorded)
            assertEquals(37_856, replay.readToEnd(64 * 1024).size)
        } finally {
            replay.close()
        }
        replay.close()

        assertEquals(listOf(262_144L, 37_856L), recorded)
    }

    @Test
    fun `partial cache reports only cached bytes when the same request continues from network`() = withCache { cache ->
        val payload = ByteArray(100) { it.toByte() }
        val hole = requireNotNull(cache.startReadWrite("song", 0L, 40L))
        try {
            val file = cache.startFile("song", 0L, 40L)
            file.writeBytes(payload.copyOf(40))
            cache.commitFile(file, 40L)
        } finally {
            cache.releaseHoleSpan(hole)
        }
        val recorded = mutableListOf<Long>()
        val source = sourceFactory(cache, payload, recorded).createDataSource()
        val spec = DataSpec.Builder().setUri("https://example.test/audio")
            .setKey("song").setLength(100L).build()
        try {
            source.open(spec)
            assertArrayEquals(payload, source.readToEnd())
        } finally {
            source.close()
        }

        assertEquals(listOf(40L), recorded)
    }

    private fun sourceFactory(
        cache: SimpleCache,
        payload: ByteArray,
        recorded: MutableList<Long>
    ): CacheDataSource.Factory {
        val repository = mock(TrafficStatsRepository::class.java)
        doAnswer { invocation ->
            recorded += invocation.getArgument<Long>(0)
            null
        }.`when`(repository).recordCacheHitBytes(anyLong())
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(DataSource.Factory { ByteArrayDataSource(payload) })
            .setCacheReadDataSourceFactory(CacheReadTrafficDataSource.Factory(repository))
            .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
    }

    private fun withCache(block: (SimpleCache) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = StandaloneDatabaseProvider(context)
        val cache = SimpleCache(temporary.newFolder(), NoOpCacheEvictor(), provider)
        try {
            block(cache)
        } finally {
            cache.release()
            provider.close()
        }
    }
}
