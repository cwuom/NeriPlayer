package moe.ouom.neriplayer.core.mod

import android.app.Application
import android.media.AudioManager
import android.os.Vibrator
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.mod.broker.ModVibration
import moe.ouom.neriplayer.ui.haptic.syncHapticFeedbackSetting
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [30, 35])
class AppModDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val device = AppModDevice(context)
    private val vibrator = shadowOf(context.getSystemService(Vibrator::class.java))

    @After
    fun tearDown() = syncHapticFeedbackSetting(true)

    @Test
    fun itVibratesOnlyWhenTheUserLikesIt() {
        vibrator.setHasVibrator(true)
        assertTrue(device.vibrate(ModVibration.Pattern(listOf(60L, 80L, 60L))))
        assertEquals(listOf(0L, 60L, 80L, 60L), vibrator.pattern.toList())
        syncHapticFeedbackSetting(false)
        assertFalse(device.vibrate(ModVibration.Preset.Click))
        syncHapticFeedbackSetting(true)
        vibrator.setHasVibrator(false)
        assertFalse(device.vibrate(ModVibration.Preset.Click))
    }

    @Test
    @Config(sdk = [35])
    fun everyNamedVibrationWorks() {
        vibrator.setHasVibrator(true)
        ModVibration.Preset.entries.forEach { assertTrue(it.id, device.vibrate(it)) }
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
