@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.lan

import android.app.Application
import android.net.Uri
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.lan.track.LanLocalIdentity
import moe.ouom.neriplayer.core.player.url.cache.isKeptForAnotherPart
import moe.ouom.neriplayer.core.player.url.cachedPlaybackDescriptorFromAudioInfo
import moe.ouom.neriplayer.core.player.url.writeCachedPlaybackDescriptor
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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
class LanHostStreamPublisherTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun aTrackIsReusedOnlyOnTheServerThatPublishedIt() = runBlocking {
        val host = mock(LanPlayerHost::class.java)
        `when`(host.application).thenReturn(ApplicationProvider.getApplicationContext<Application>())
        val file = temporary.newFile("track.mp3").apply { writeBytes(ByteArray(128) { 65 }) }
        val song = SongItem(1, "Track", "Artist", "Album", 0, 60_000, null, mediaUri = file.toURI().toString())
        val track = checkNotNull(LanLocalIdentity.track(song))
        val first = LanMediaServer()
        val second = LanMediaServer()
        val publisher = LanHostStreamPublisher(host)
        try {
            publisher.server = first
            val original = publisher.offer(track, song, refresh = false)
            assertSame(original, publisher.offer(track, song, refresh = false))
            publisher.server = second
            val replacement = publisher.offer(track, song, refresh = false)
            assertNotEquals(original.streamResource.mediaId, replacement.streamResource.mediaId)
            assertSame(replacement, publisher.offer(track, song, refresh = false))
        } finally {
            publisher.clear()
            first.stop()
            second.stop()
            LanLocalIdentity.clear()
        }
    }

    /** 房间没有外网时只能靠缓存，更新前存下的那份也要找得到 */
    @Test fun aCopyKeptByAnOlderVersionIsSharedWithTheRoom() = runBlocking {
        val oldKey = "bili-8-high"
        val info = PlaybackAudioInfo(PlaybackAudioSource.BILIBILI, qualityKey = "high", mimeType = "audio/mp4")
        val application = ApplicationProvider.getApplicationContext<Application>()
        ShadowStatFs.registerStats(application.cacheDir, 100_000, 90_000, 80_000)
        val provider = StandaloneDatabaseProvider(application)
        val cache = SimpleCache(temporary.newFolder(), NoOpCacheEvictor(), provider)
        val source = CacheDataSource.Factory().setCache(cache)
            .setUpstreamDataSourceFactory { ByteArrayDataSource(ByteArray(64) { 7 }) }.createDataSource()
        DataSourceInputStream(source, DataSpec.Builder().setUri(Uri.EMPTY).setKey(oldKey).build()).use { it.readBytes() }
        cache.writeCachedPlaybackDescriptor(oldKey, cachedPlaybackDescriptorFromAudioInfo(info, null, "old"))
        val song = SongItem(8, "Whole concert", "UP", "Bilibili", 0, 60_000, null,
            channelId = ListenTogetherChannels.BILIBILI, audioId = "8")
        val host = mock(LanPlayerHost::class.java)
        `when`(host.application).thenReturn(application)
        `when`(host.awaitPlaybackMediaCache()).thenReturn(cache)
        `when`(host.currentPlaybackCache).thenReturn(cache)
        `when`(host.computeCacheKey(song)).thenReturn("bili-8-n0123456789abcdef-high")
        `when`(host.readVerifiedCacheForRoom(oldKey, song)).thenReturn(
            SongUrlResult.Success("http://offline.cache/$oldKey", audioInfo = info, representationIdentity = "old")
        )
        val server = LanMediaServer()
        val publisher = LanHostStreamPublisher(host).apply { this.server = server }
        try {
            val track = ListenTogetherTrack("bilibili:8", ListenTogetherChannels.BILIBILI, "8", name = song.name, artist = song.artist)
            assertEquals("audio/mp4", publisher.offer(track, song, refresh = false).streamResource.mimeType)
            assertFalse(cache.isKeptForAnotherPart(oldKey, song))
            val chorus = song.copy(name = "Chorus")
            assertTrue(cache.isKeptForAnotherPart(oldKey, chorus))

            // 另一首在登记之前就查到了这一份，也不能再用
            `when`(host.computeCacheKey(chorus)).thenReturn("bili-8-nfedcba9876543210-high")
            `when`(host.readVerifiedCacheForRoom(oldKey, chorus)).thenReturn(
                SongUrlResult.Success("http://offline.cache/$oldKey", audioInfo = info, representationIdentity = "old")
            )
            val late = LanHostStreamPublisher(host).apply { this.server = server }
            val error = runCatching { late.offer(track, chorus, refresh = false) }.exceptionOrNull()
            assertEquals("the room has to load the part itself", "SOURCE", error?.message)
        } finally {
            publisher.clear()
            server.stop()
            cache.release()
            provider.close()
        }
    }
}
