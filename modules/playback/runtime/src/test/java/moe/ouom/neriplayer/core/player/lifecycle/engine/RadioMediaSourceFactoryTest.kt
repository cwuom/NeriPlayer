package moe.ouom.neriplayer.core.player.lifecycle.engine

import android.app.Application
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.server.ServerRadioRef
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class RadioMediaSourceFactoryTest {
    private val profileId = "9e8a8fc4-1e35-4b5a-884d-8bb2423cc791"
    private val cached = mock(MediaSource.Factory::class.java)
    private val live = mock(MediaSource.Factory::class.java)
    private val factory = RadioMediaSourceFactory(cached, live)

    private fun item(mediaUri: String?) = MediaItem.Builder().setMediaId("1|Album|${mediaUri.orEmpty()}").setUri("https://radio.test/live.m3u8").build()

    @Test
    fun `only radio stations skip the playback cache`() {
        val station = item(ServerRadioRef(profileId, "one").toSong("Night", "radio.test", null).mediaUri)
        val others = listOf(item(ServerSongRef(profileId, "radio").mediaUri), item(null), item("https://radio.test/radio/1.mp3"))
        val liveSource = mock(MediaSource::class.java)
        val cachedSource = mock(MediaSource::class.java)
        `when`(live.createMediaSource(station)).thenReturn(liveSource)
        others.forEach { `when`(cached.createMediaSource(it)).thenReturn(cachedSource) }

        assertSame(liveSource, factory.createMediaSource(station))
        others.forEach { assertSame(cachedSource, factory.createMediaSource(it)) }
    }

    @Test
    fun `settings reach both kinds of sources`() {
        val policy = DefaultLoadErrorHandlingPolicy()
        assertSame(factory, factory.setLoadErrorHandlingPolicy(policy))
        verify(cached).setLoadErrorHandlingPolicy(policy)
        verify(live).setLoadErrorHandlingPolicy(policy)
    }
}
