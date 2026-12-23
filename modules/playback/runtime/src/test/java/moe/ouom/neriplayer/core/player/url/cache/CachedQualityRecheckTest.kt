@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.url.cache

import android.content.Context
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CachedQualityRecheckTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private lateinit var provider: StandaloneDatabaseProvider
    private lateinit var cache: SimpleCache
    private var now = TimeUnit.DAYS.toMillis(100)
    private var online = true
    private var storable = true
    private var current = true
    private var answer: () -> String? = { "lossless" }
    private var asked = 0

    @Before
    fun openCache() {
        provider = StandaloneDatabaseProvider(ApplicationProvider.getApplicationContext<Context>())
        cache = SimpleCache(temporary.newFolder("cache"), NoOpCacheEvictor(), provider)
        val hole = checkNotNull(cache.startReadWriteNonBlocking(KEY, 0L, 4L))
        val file = cache.startFile(KEY, 0L, 4L)
        file.writeBytes(byteArrayOf(1, 2, 3, 4))
        cache.commitFile(file, 4L)
        cache.releaseHoleSpan(hole)
    }

    @After
    fun closeCache() {
        cache.release()
        provider.close()
    }

    @Test
    fun `a better quality is used by the next playback`() = runTest {
        val recheck = recheck()

        recheck.checkInBackground(SONG, KEY, info("exhigh"))
        assertFalse(recheck.hasBetterQualityOnline(KEY))
        advanceUntilIdle()

        assertEquals(1, asked)
        assertTrue(recheck.hasBetterQualityOnline(KEY))
        online = false
        assertFalse("offline playback keeps the cached copy", recheck.hasBetterQualityOnline(KEY))

        online = true
        recheck.settle(KEY)
        assertFalse(recheck.hasBetterQualityOnline(KEY))
    }

    @Test
    fun `the platform is asked at most once a day`() = runTest {
        answer = { "exhigh" }
        val recheck = recheck()

        repeat(3) {
            recheck.checkInBackground(SONG, KEY, info("exhigh"))
            advanceUntilIdle()
        }
        assertEquals(1, asked)
        assertFalse(recheck.hasBetterQualityOnline(KEY))

        now += TimeUnit.DAYS.toMillis(1)
        recheck.checkInBackground(SONG, KEY, info("exhigh"))
        advanceUntilIdle()
        assertEquals(2, asked)
    }

    @Test
    fun `a full disk keeps the copy at hand`() = runTest {
        val recheck = recheck()
        recheck.checkInBackground(SONG, KEY, info("exhigh"))
        advanceUntilIdle()
        assertTrue(recheck.hasBetterQualityOnline(KEY))

        storable = false

        assertFalse(recheck.hasBetterQualityOnline(KEY))
    }

    @Test
    fun `a failed question is asked again next time`() = runTest {
        answer = { throw IOException("reset") }
        val recheck = recheck()

        repeat(2) {
            recheck.checkInBackground(SONG, KEY, info("exhigh"))
            advanceUntilIdle()
        }

        assertEquals(2, asked)
        assertFalse(recheck.hasBetterQualityOnline(KEY))
    }

    @Test
    fun `good enough or skipped songs are not checked`() = runTest {
        val recheck = recheck()

        recheck.checkInBackground(SONG, KEY, info("lossless"))
        recheck.checkInBackground(SONG, KEY, null)
        current = false
        recheck.checkInBackground(SONG, KEY, info("exhigh"))
        advanceUntilIdle()

        assertEquals(0, asked)
    }

    private fun TestScope.recheck() = CachedQualityRecheck(
        port = object : CachedQualityRecheckPort {
            override fun cache() = this@CachedQualityRecheckTest.cache
            override fun ioScope(): CoroutineScope = this@recheck
            override fun isNetworkUsable() = online
            override fun canStoreAudio() = storable
            override fun isCurrentSong(song: SongItem) = current
            override fun wantedQuality(song: SongItem) = "lossless"
            override suspend fun availableQuality(song: SongItem, betterThan: String): String? {
                asked++
                return answer()
            }
        },
        nowMs = { now }
    )

    private fun info(quality: String) = PlaybackAudioInfo(source = PlaybackAudioSource.NETEASE, qualityKey = quality)

    private companion object {
        const val KEY = "netease-1-lossless"
        val SONG = SongItem(1L, "Song", "Artist", "Album", 1L, 1_000L, null)
    }
}
