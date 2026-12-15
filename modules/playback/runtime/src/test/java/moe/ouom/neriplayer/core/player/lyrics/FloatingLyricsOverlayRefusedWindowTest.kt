package moe.ouom.neriplayer.core.player.lyrics

import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Duration
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowWindowManagerImpl

@RunWith(AndroidJUnit4::class)
@Config(sdk = [29])
class FloatingLyricsOverlayRefusedWindowTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val refusing = RefusingWindowApplication(app)
    private val overlay = FloatingLyricsOverlayController()
    private val windowShadow: ShadowWindowManagerImpl
        get() = Shadow.extract(app.getSystemService(Context.WINDOW_SERVICE))

    @Before
    fun setUp() {
        ShadowSettings.setCanDrawOverlays(true)
        overlay.initialize(refusing)
    }

    @After
    fun tearDown() {
        overlay.release()
        idle()
    }

    @Test
    fun `a refused overlay window does not crash and is retried on the next show`() {
        refusing.refuse = true
        overlay.updatePreferences(FloatingLyricsPreferences(enabled = true, revealAnimationEnabled = false))
        overlay.updateContent("current", null)
        idle()

        assertEquals(1, refusing.attempts)
        assertTrue(windowShadow.views.filterIsInstance<LinearLayout>().isEmpty())

        refusing.refuse = false
        overlay.updateContent("next", null)
        idle()

        assertEquals(2, refusing.attempts)
        assertEquals(1, windowShadow.views.filterIsInstance<LinearLayout>().size)
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
    }

    /** 模拟悬浮窗权限被收回或厂商系统拒绝窗口：addView 抛 BadTokenException */
    private class RefusingWindowApplication(base: Context) : Application() {
        var refuse = false
        var attempts = 0
        private val real = base.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        private val windowManager = object : WindowManager by real {
            override fun addView(view: View, params: ViewGroup.LayoutParams) {
                attempts++
                if (refuse) throw WindowManager.BadTokenException("overlay permission revoked")
                real.addView(view, params)
            }
        }

        init {
            attachBaseContext(base)
        }

        override fun getSystemService(name: String): Any? =
            if (name == Context.WINDOW_SERVICE) windowManager else super.getSystemService(name)
    }
}
