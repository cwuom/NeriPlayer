package moe.ouom.neriplayer.ui.tv.player

import android.app.Application
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.ui.input.key.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [28, 35])
class TvControlsVisibilityTest {
    private val controls = TvControlsVisibility { 5L }.apply { shown = false }

    private fun press(code: Int) = controls.onKey(KeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, code)))

    @Test
    fun anArrowKeyWakesTheHiddenButtonsAndDoesNothingElse() {
        assertTrue(press(AndroidKeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(5L, controls.lastUsedAt)
        controls.shown = true
        assertFalse(press(AndroidKeyEvent.KEYCODE_DPAD_RIGHT))
    }

    @Test
    fun playbackVolumeAndBackKeysKeepTheirOwnMeaning() {
        listOf(AndroidKeyEvent.KEYCODE_MEDIA_NEXT, AndroidKeyEvent.KEYCODE_VOLUME_UP, AndroidKeyEvent.KEYCODE_BACK).forEach { assertFalse(press(it)) }
        assertEquals(0L, controls.lastUsedAt)
    }

    @Test
    @Config(sdk = [35])
    fun theSameKeysCountAsOnNewSystems() {
        val volume = setOf(AndroidKeyEvent.KEYCODE_VOLUME_UP, AndroidKeyEvent.KEYCODE_VOLUME_DOWN, AndroidKeyEvent.KEYCODE_VOLUME_MUTE)
        val system = (0..AndroidKeyEvent.getMaxKeyCode()).filterTo(HashSet()) { AndroidKeyEvent.isMediaSessionKey(it) }
        assertEquals(system + volume, SoundKeys)
    }
}
