package moe.ouom.neriplayer.core.player.service.presentation

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.view.KeyEvent
import moe.ouom.neriplayer.core.player.service.PlaybackMediaButtonReceiver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AndroidPlaybackSessionMediaButtonTest {
    private val port = AndroidPlaybackServicePresentationPort(RuntimeEnvironment.getApplication())

    @After
    fun tearDown() = port.releaseSessionForDestroy()

    @Test
    @Config(sdk = [28])
    fun `the initial session state already accepts media keys`() {
        val state = initialMediaSessionPlaybackState()
        val required = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS
        assertEquals(required, state.actions and required)
        assertEquals(PlaybackState.STATE_NONE, state.state)
    }

    @Test
    @Config(sdk = [28])
    fun `session creation registers the pending intent receiver path`() {
        port.initializeSession(object : MediaSession.Callback() {})
        assertNotNull(port.sessionOrNull())
    }

    @Test
    @Config(sdk = [28])
    fun `the system can fill the key event into the receiver pending intent`() {
        val app = RuntimeEnvironment.getApplication()
        val receiver = ComponentName(app, PlaybackMediaButtonReceiver::class.java)
        val fillIn = Intent().putExtra(
            Intent.EXTRA_KEY_EVENT,
            KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT),
        )
        mediaButtonReceiverPendingIntent(app, receiver).send(app, 0, fillIn)

        val delivered = shadowOf(app).broadcastIntents.single()
        assertEquals(receiver, delivered.component)
        assertEquals(KeyEvent.KEYCODE_MEDIA_NEXT, mediaButtonKeyEvent(delivered)?.keyCode)
    }

    @Test
    @Config(sdk = [31])
    fun `session creation registers the broadcast receiver path on api 31`() {
        port.initializeSession(object : MediaSession.Callback() {})
        assertNotNull(port.sessionOrNull())
    }
}
