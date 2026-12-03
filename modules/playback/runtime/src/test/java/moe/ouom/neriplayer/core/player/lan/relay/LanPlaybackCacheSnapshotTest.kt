@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan.relay

import android.app.Application
import android.content.Context
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.Proxy
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.engine.datasource.ConditionalHttpDataSourceFactory
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.core.player.lan.LanHostStreamPublisher
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.core.player.url.CACHED_PLAYBACK_CACHE_UNSAFE_METADATA_KEY
import moe.ouom.neriplayer.core.player.url.cachedPlaybackDescriptorFromAudioInfo
import moe.ouom.neriplayer.core.player.url.writeCachedPlaybackDescriptor
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlaybackUrlCandidate
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import moe.ouom.neriplayer.platform.bilibili.auth.BiliCookieRepository
import moe.ouom.neriplayer.platform.youtube.auth.YouTubeAuthRepository
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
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

    @Test fun insufficientSnapshotStorageLeavesTheVerifiedCacheAvailable() = withCache { cache ->
        store(cache)
        val directory = temporary.newFolder()
        ShadowStatFs.registerStats(directory, 100_000, 2_000, 1_000)

        assertNull(LanPlaybackCacheSnapshot.create(cache, key, directory, info, bytes.size.toLong(), representation, { true }))

        assertEquals(bytes.size.toLong(), cache.cacheSpace)
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun aVerifiedCacheLargerThanTheSnapshotLimitRemainsAvailable() = withCache { cache ->
        val length = 1024L * 1024 * 1024 + 1
        val hole = cache.startReadWrite(key, 0, length)
        try {
            val file = cache.startFile(key, 0, length)
            RandomAccessFile(file, "rw").use { it.setLength(length) }
            cache.commitFile(file, length)
        } finally { cache.releaseHoleSpan(hole) }
        setLength(cache, length)
        cache.writeCachedPlaybackDescriptor(key, cachedPlaybackDescriptorFromAudioInfo(info, length, representation))
        val directory = temporary.newFolder()

        assertNull(LanPlaybackCacheSnapshot.create(cache, key, directory, info, length, representation, { true }))

        assertEquals(length, cache.cacheSpace)
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun thePublisherServesTheOriginWhenASnapshotCannotBeWritten() = withCache { cache ->
        store(cache)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val directory = File(app.cacheDir, "lan-complete-audio")
        ShadowStatFs.registerStats(directory, 100_000, 2_000, 1_000)
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns { listOf(loopback) }.build()
        val cookies = mock(BiliCookieRepository::class.java)
        `when`(cookies.cookieFlow).thenReturn(MutableStateFlow(emptyMap()))
        val auth = mock(YouTubeAuthRepository::class.java)
        `when`(auth.authFlow).thenReturn(MutableStateFlow(YouTubeAuthBundle()))
        val factory = ConditionalHttpDataSourceFactory(OkHttpDataSource.Factory(client), cookies, auth)
        val repositories = mock(PlayerRepositoryDependencies::class.java)
        `when`(repositories.sharedOkHttpClient).thenReturn(client)
        val song = SongItem(42, "Track", "Artist", "Album", 0, 180_000, null,
            channelId = ListenTogetherChannels.NETEASE, audioId = "42")
        val originBytes = ByteArray(128 * 1024) { 65 }
        val origin = MockWebServer()
        val server = LanMediaServer()
        val snapshotProgress = mutableListOf<Long>()
        val publisher = LanHostStreamPublisher().apply {
            this.server = server
            onProgress = { received, _, _ -> snapshotProgress += received }
        }
        val previousApp = PlayerManager.engine.applicationForTest
        val previousCache = PlayerManager.cache
        val previousFactory = PlayerManager.conditionalHttpFactory
        val previousSong = PlayerManager.currentSongFlow.value
        val previousUrl = PlayerManager.currentMedia.mediaUrl.value
        val previousCandidates = PlayerManager.playbackAttempt.candidates
        val previousIndex = PlayerManager.playbackAttempt.activeUrlIndex
        try {
            origin.start(loopback, 0)
            origin.enqueue(MockResponse.Builder().body(Buffer().write(originBytes))
                .addHeader("Content-Type", "audio/flac").addHeader("ETag", "\"track-v1\"").build())
            server.start(5_000, true)
            val token = server.grant("member")
            PlayerTestEnvironment.install(repositories = repositories)
            PlayerManager.engine.installForTest(application = app, cache = cache, conditionalHttpFactory = factory)
            val originUrl = origin.url("/track.flac").newBuilder().host("music.126.net").build().toString()
            PlayerManager.nowPlaying.publishCurrentSong(song)
            PlayerManager.currentMedia.publishMediaUrl(originUrl)
            PlayerManager.playbackAttempt.overrideForTest { copy(candidates = listOf(PlaybackUrlCandidate(originUrl, cacheKeyOverride = key))) }
            PlayerManager.playbackAttempt.overrideForTest { copy(activeUrlIndex = 0) }
            publisher.captureCurrentSource()

            val resource = publisher.offer(checkNotNull(LanPlaybackBinding.track(song)), song, refresh = false).streamResource

            assertNull(resource.sha256)
            assertEquals(listOf(0L), snapshotProgress)
            assertEquals(bytes.size.toLong(), cache.cacheSpace)
            assertTrue(directory.listFiles()!!.isEmpty())
            val request = Request.Builder().url("http://127.0.0.1:${server.listeningPort}/media/${resource.mediaId}")
                .header("Authorization", "Bearer $token").header("Range", "bytes=0-1023").build()
            client.newCall(request).execute().use { response ->
                assertEquals(206, response.code)
                assertArrayEquals(originBytes.copyOf(1024), response.body.bytes())
            }
        } finally {
            publisher.clear()
            server.stop()
            origin.close()
            factory.close()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
            PlayerManager.playbackAttempt.overrideForTest { copy(activeUrlIndex = previousIndex) }
            PlayerManager.playbackAttempt.overrideForTest { copy(candidates = previousCandidates) }
            PlayerManager.currentMedia.publishMediaUrl(previousUrl)
            PlayerManager.nowPlaying.publishCurrentSong(previousSong)
            PlayerManager.engine.installForTest(conditionalHttpFactory = previousFactory)
            PlayerManager.engine.installForTest(cache = previousCache)
            PlayerManager.engine.installForTest(application = previousApp)
            PlayerTestEnvironment.reset()
        }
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

    private fun setLength(cache: SimpleCache, length: Long = bytes.size.toLong()) {
        cache.applyContentMetadataMutations(key, ContentMetadataMutations().apply {
            ContentMetadataMutations.setContentLength(this, length)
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
