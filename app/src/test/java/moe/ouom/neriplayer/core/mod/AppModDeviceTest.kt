package moe.ouom.neriplayer.core.mod

import android.app.Application
import android.media.AudioManager
import android.os.Vibrator
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import moe.ouom.neriplayer.mod.haptic.ModVibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [31, 35])
class AppModDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val device = AppModDevice(context, CoroutineScope(Dispatchers.Unconfined))

    @Test
    fun itVibratesLikeThePhoneCan() {
        shadowOf(context.getSystemService(Vibrator::class.java)).setHasVibrator(true)
        assertTrue(device.vibrate(ModVibration.Pattern(listOf(60L))))
        assertTrue(device.haptics().on)
    }

    @Test
    fun theVolumeIsTheOneOfTheVolumeKeys() {
        val audio = context.getSystemService(AudioManager::class.java)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 4, 0)
        assertEquals(4 to audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), device.volume().let { it.level to it.max })
        device.setVolume(3)
        assertEquals(3, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        device.setVolume(-1)
        assertEquals("never below what the system allows", 0, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
    }
}
