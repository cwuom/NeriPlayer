package moe.ouom.neriplayer.core.player.service

import android.app.Application
import android.content.Intent
import android.view.KeyEvent
import androidx.core.content.IntentCompat
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class)
class PlaybackMediaButtonReceiverTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() = PlayerTestEnvironment.install()

    @After
    fun tearDown() = PlayerTestEnvironment.reset()

    @Test
    fun `media button forwards the key event to the playback service`() {
        val key = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT)
        PlaybackMediaButtonReceiver().onReceive(
            app,
            Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, key),
        )
        val started = shadowOf(app).nextStartedService
        assertEquals(AudioPlayerService::class.java.name, started.component?.className)
        assertEquals(Intent.ACTION_MEDIA_BUTTON, started.action)
        assertEquals("media_button_receiver", started.getStringExtra(AudioPlayerService.EXTRA_START_SOURCE))
        val forwarded = IntentCompat.getParcelableExtra(started, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        assertEquals(KeyEvent.KEYCODE_MEDIA_NEXT, forwarded?.keyCode)
    }

    @Test
    fun `other broadcasts never start the service`() {
        PlaybackMediaButtonReceiver().onReceive(app, Intent(Intent.ACTION_SCREEN_ON))
        assertNull(shadowOf(app).nextStartedService)
    }
}
