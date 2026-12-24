package moe.ouom.neriplayer.core.mod

import android.app.Application
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.ShadowMediaPlayer.State

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [31, 35])
class ModSoundPlayerTest {
    private val made = mutableListOf<MediaPlayer>()
    private val sounds = ModSoundPlayer { MediaPlayer().also { made += it } }
    private var millis = 300

    @Before
    fun anySoundCanBeRead() = ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(millis, 0) }

    private fun state(index: Int) = shadowOf(made[index]).state

    @Test
    fun aNewSoundTakesOverAndTheLastOneCleansUp() {
        sounds.play(byteArrayOf(1), 0.5f)
        assertEquals(State.STARTED to 0.5f, state(0) to shadowOf(made[0]).leftVolume)
        sounds.play(byteArrayOf(2), 1f)
        assertEquals(listOf(State.END, State.STARTED), made.indices.map(::state))
        shadowOf(made[1]).invokeCompletionListener()
        assertEquals("nothing is kept after the end", State.END, state(1))
    }

    @Test
    fun aSongIsNotAShortSound() {
        millis = 10_001
        assertEquals("the sound is longer than 10 seconds", assertThrows(IOException::class.java) { sounds.play(byteArrayOf(1), 1f) }.message)
        assertEquals(State.END, state(0))
    }

    @Test
    fun aFileThePhoneCannotReadIsExplained() {
        ShadowMediaPlayer.setMediaInfoProvider { null }
        assertEquals("this phone cannot play the sound", assertThrows(IOException::class.java) { sounds.play(byteArrayOf(1), 1f) }.message)
        assertEquals(State.END, state(0))
    }

    @Test
    fun aSilentPhoneStaysSilent() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val audio = context.getSystemService(AudioManager::class.java)
        val device = AppModDevice(context, CoroutineScope(Dispatchers.Unconfined))
        audio.setStreamVolume(AudioManager.STREAM_SYSTEM, 0, 0)
        assertFalse(device.sound(byteArrayOf(1), 1f))
        audio.setStreamVolume(AudioManager.STREAM_SYSTEM, 3, 0)
        assertTrue(device.sound(byteArrayOf(1), 1f))
        shadowOf(Looper.getMainLooper()).idle()
    }
}
