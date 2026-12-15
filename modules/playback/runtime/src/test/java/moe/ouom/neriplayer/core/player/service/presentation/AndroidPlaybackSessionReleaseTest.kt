package moe.ouom.neriplayer.core.player.service.presentation

import android.app.Application
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.view.KeyEvent
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class AndroidPlaybackSessionReleaseTest {
    private val port = AndroidPlaybackServicePresentationPort(RuntimeEnvironment.getApplication())
    private val callback = object : MediaSession.Callback() {}

    @After
    fun tearDown() = port.releaseSessionForDestroy()

    @Test
    fun `updates reach a live session`() {
        port.initializeSession(callback)

        publishEverything()

        assertNotNull(port.sessionOrNull())
    }

    @Test
    fun `a session released after a foreground failure is dropped and late updates are ignored`() {
        port.initializeSession(callback)
        val released = port.sessionOrNull()

        port.releaseSessionAfterForegroundFailure("test")

        assertNull(port.sessionOrNull())
        // 排队中的元数据、状态和媒体键在释放后到达，不能抛异常
        publishEverything()

        port.initializeSession(callback)
        assertNotSame("the next start builds a fresh session", released, port.sessionOrNull())
    }

    @Test
    fun `updates before any session exists are ignored`() {
        publishEverything()

        assertNull(port.sessionOrNull())
    }

    private fun publishEverything() {
        port.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Song").build())
        port.setQueue(emptyList(), 0, null, null)
        port.setPlaybackState(initialMediaSessionPlaybackState())
        port.dispatchMediaButtonIntent(
            Intent(Intent.ACTION_MEDIA_BUTTON)
                .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
        )
        port.dispatchMediaButtonIntent(null)
    }
}
