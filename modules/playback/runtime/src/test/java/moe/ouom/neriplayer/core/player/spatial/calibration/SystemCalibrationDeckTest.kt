package moe.ouom.neriplayer.core.player.spatial.calibration

import android.app.Application
import android.content.Context
import android.media.AudioManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28, 35])
class SystemCalibrationDeckTest {
    private val context = RuntimeEnvironment.getApplication()
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    @Test
    fun `without the permission nothing is recorded and the volume goes back`() {
        manager.setStreamVolume(AudioManager.STREAM_MUSIC, 3, 0)
        val deck = SystemCalibrationDeck(context, Dispatchers.Unconfined)
        val live = LiveRecording(FloatArray(CalibrationSweep.RATE))
        val sweep = CalibrationSweep.sound(0.1f)
        assertThrows(NoMicrophoneException::class.java) {
            runBlocking { deck.hold { deck.play(CalibrationStep.plain, sweep, 1f, live) } }
        }
        assertThrows(NoMicrophoneException::class.java) {
            runBlocking { deck.hold { deck.tryOut(sweep, sweep, 1f, live) } }
        }
        assertEquals(0, live.recorded.value)
        assertEquals(3, manager.getStreamVolume(AudioManager.STREAM_MUSIC))
    }
}
