package moe.ouom.neriplayer.core.player.spatial.calibration

import android.app.Application
import android.content.Context
import android.media.AudioManager
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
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
        for (sound in listOf(CalibrationScore(CalibrationStep.spread, sweep, sweep), TryOutScore(sweep, sweep))) {
            assertThrows(NoMicrophoneException::class.java) { runBlocking { deck.hold { deck.play(sound, 1f, live) } } }
        }
        assertEquals(0, live.recorded.value)
        assertEquals(3, manager.getStreamVolume(AudioManager.STREAM_MUSIC))
    }

    /** 正在通话时要不到声音，这时放出来的会和它混在一起 */
    @Test
    fun `nothing is played while something else keeps the sound`() {
        manager.setStreamVolume(AudioManager.STREAM_MUSIC, 3, 0)
        shadowOf(manager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        var played = false
        assertThrows(IOException::class.java) { runBlocking { SystemCalibrationDeck(context, Dispatchers.Unconfined).hold { played = true } } }
        assertEquals(false, played)
        assertEquals(3, manager.getStreamVolume(AudioManager.STREAM_MUSIC))
    }
}
