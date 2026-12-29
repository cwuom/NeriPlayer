package moe.ouom.neriplayer.core.player.lan

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.lan.track.LanLocalIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
}
