package moe.ouom.neriplayer.core.player.lyrics

import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Duration
import moe.ouom.neriplayer.core.player.lyrics.floating.island.SideLyricsIslandView
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsSideIsland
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

    @Test
    fun `the overlay window is added at its saved position instead of the top left corner`() {
        overlay.updatePreferences(
            FloatingLyricsPreferences(enabled = true, revealAnimationEnabled = false, positionX = 0.5f, positionY = 0.8f)
        )
        overlay.updateContent("current", null)
        idle()

        val addedAt = requireNotNull(refusing.addedAt) { "the overlay window was never added" }
        assertTrue("the first frame must already sit at the saved height, was y=${addedAt.second}", addedAt.second > 0)
        idle()
        val settled = windowShadow.views.filterIsInstance<LinearLayout>().single().layoutParams as WindowManager.LayoutParams
        assertEquals(addedAt.first, settled.x)
        // 首帧高度是估的，量完后只会按估计误差微调，不会再从屏幕顶部跳下来
        val drift = kotlin.math.abs(settled.y - addedAt.second)
        assertTrue("the first layout pass moved the window by $drift px", drift < settled.y / 4)
    }

    @Test
    fun `lyrics stay on screen when the system refuses the side island`() {
        val horizontal = FloatingLyricsPreferences(enabled = true, revealAnimationEnabled = false)
        val island = horizontal.copy(sideIsland = FloatingLyricsSideIsland(enabled = true))
        overlay.updatePreferences(horizontal)
        overlay.updateContent("current", null)
        idle()

        refusing.refuse = true
        overlay.updatePreferences(island)
        idle()
        assertTrue(windowShadow.views.single() is LinearLayout)

        refusing.refuse = false
        overlay.updateContent("next", null)
        idle()
        assertTrue(windowShadow.views.single() is SideLyricsIslandView)
    }

    @Test
    fun `restoring only the other side moves the island window`() {
        val onRight = FloatingLyricsPreferences(enabled = true, sideIsland = FloatingLyricsSideIsland(enabled = true))
        overlay.updatePreferences(onRight)
        overlay.updateContent("current", null)
        idle()
        refusing.updatedGravity = null

        overlay.updatePreferences(onRight.copy(sideIsland = onRight.sideIsland.copy(onRightEdge = false)))
        idle()

        assertEquals(Gravity.TOP or Gravity.LEFT, refusing.updatedGravity)
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
    }

    /** 模拟悬浮窗权限被收回或厂商系统拒绝窗口：addView 抛 BadTokenException */
    private class RefusingWindowApplication(base: Context) : Application() {
        var refuse = false
        var attempts = 0
        /** addView 那一刻窗口参数里的位置 */
        var addedAt: Pair<Int, Int>? = null
        var updatedGravity: Int? = null
        private val real = base.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        private val windowManager = object : WindowManager by real {
            override fun addView(view: View, params: ViewGroup.LayoutParams) {
                attempts++
                if (refuse) throw WindowManager.BadTokenException("overlay permission revoked")
                addedAt = (params as? WindowManager.LayoutParams)?.let { it.x to it.y }
                real.addView(view, params)
            }

            override fun updateViewLayout(view: View, params: ViewGroup.LayoutParams) {
                updatedGravity = (params as? WindowManager.LayoutParams)?.gravity
                real.updateViewLayout(view, params)
            }
        }

        init {
            attachBaseContext(base)
        }

        override fun getSystemService(name: String): Any? =
            if (name == Context.WINDOW_SERVICE) windowManager else super.getSystemService(name)
    }
}
