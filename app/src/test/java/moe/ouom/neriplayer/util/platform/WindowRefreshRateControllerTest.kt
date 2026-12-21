package moe.ouom.neriplayer.util.platform

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDisplayManager

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class WindowRefreshRateControllerTest {
    private val requests = mutableListOf<Pair<Boolean, Boolean>>()
    private val controller = WindowRefreshRateController { high, ambient ->
        requests += high to ambient
        ambient
    }

    @Test
    fun `a touch wakes an idle player immediately and release only rearms the timer`() {
        openPlayer()
        advance(AMBIENT_REFRESH_RATE_IDLE_MS)
        assertEquals(listOf(true to true), requests)
        controller.onTouch(true)
        assertEquals(true to false, requests.last())
        advance(5_000)
        controller.onTouch(false)
        advance(AMBIENT_REFRESH_RATE_IDLE_MS - 1)
        assertEquals(2, requests.size)
        advance(1)
        assertEquals(listOf(true to true, true to false, true to true), requests)
    }

    @Test
    fun `touch and system back clear both 60 Hz votes before the next frame`() {
        Robolectric.buildActivity(Activity::class.java).setup().use { host ->
            val activity = host.get()
            val player = View(activity)
            activity.setContentView(player)
            val display = checkNotNull(activity.window.decorView.display)
            val previousModes = display.supportedModes
            val current = display.mode
            val modes = listOf(60f, 120f).mapIndexed { index, rate ->
                ShadowDisplayManager.ModeBuilder.modeBuilder(current.modeId + index)
                    .setWidth(current.physicalWidth)
                    .setHeight(current.physicalHeight)
                    .setRefreshRate(rate)
                    .build()
            }
            val refresh = WindowRefreshRateController(activity::applyPreferredHighRefreshRate)
            try {
                ShadowDisplayManager.setSupportedModes(display.displayId, *modes.toTypedArray())
                refresh.onPreferredRate(true)
                refresh.onResumed(true)
                refresh.onPlayerVisible(true)
                val attributes = activity.window.attributes
                for (gesture in listOf(refresh::onTouch, refresh::onBackGesture)) {
                    advance(AMBIENT_REFRESH_RATE_IDLE_MS)
                    assertEquals(60f, attributes.preferredRefreshRate, 0f)
                    assertEquals(current.modeId, attributes.preferredDisplayModeId)
                    assertEquals(60f, player.requestedFrameRate, 0f)
                    gesture(true)
                    assertEquals(120f, attributes.preferredRefreshRate, 0f)
                    assertEquals(0, attributes.preferredDisplayModeId)
                    assertEquals(View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT, player.requestedFrameRate, 0f)
                    gesture(false)
                }
            } finally {
                refresh.onResumed(false)
                ShadowDisplayManager.setSupportedModes(display.displayId, *previousModes)
            }
        }
    }

    @Test
    fun `predictive back without a touch remains interactive through cancellation`() {
        openPlayer()
        advance(AMBIENT_REFRESH_RATE_IDLE_MS)
        controller.onBackGesture(true)
        assertEquals(true to false, requests.last())
        controller.onTouch(false)
        advance(6_000)
        assertEquals(2, requests.size)
        controller.onBackGesture(false)
        advance(AMBIENT_REFRESH_RATE_IDLE_MS)
        assertEquals(true to true, requests.last())
        controller.onPlayerVisible(false)
        advance(6_000)
        assertEquals(true to false, requests.last())
    }

    @Test
    fun `successive taps never reapply window settings while the player is awake`() {
        openPlayer()
        repeat(4) {
            controller.onTouch(true)
            controller.onTouch(false)
            advance(1_000)
        }
        assertEquals(0, requests.size)
        advance(2_000)
        assertEquals(listOf(true to true), requests)
        controller.onInteraction()
        assertEquals(true to false, requests.last())
    }

    @Test
    fun `pause cancels pending work and pressure respects the system refresh preference`() {
        controller.onPreferredRate(false)
        controller.onResumed(true)
        controller.onPowerPressure(true)
        requests.clear()
        advance(1_000)
        controller.onResumed(false)
        advance(6_000)
        assertEquals(0, requests.size)
        controller.onResumed(true)
        advance(AMBIENT_REFRESH_RATE_IDLE_MS)
        assertEquals(false to true, requests.last())
        controller.onPowerPressure(false)
        assertEquals(false to false, requests.last())
    }

    private fun openPlayer() {
        controller.onPreferredRate(true)
        controller.onResumed(true)
        controller.onPlayerVisible(true)
        requests.clear()
    }

    private fun advance(millis: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
    }
}
