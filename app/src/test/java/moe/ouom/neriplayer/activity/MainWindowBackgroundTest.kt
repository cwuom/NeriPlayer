package moe.ouom.neriplayer.activity

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.Window
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class MainWindowBackgroundTest {

    @Test
    @Suppress("DEPRECATION")
    fun `light theme keeps both system bars transparent without contrast scrims`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.enableEdgeToEdge()
        assertTrue(
            "edge-to-edge enables the navigation bar contrast scrim by default",
            activity.window.isNavigationBarContrastEnforced
        )

        activity.window.applyMainWindowBackground(isDark = false)

        val window = activity.window
        assertFalse(window.isNavigationBarContrastEnforced)
        assertFalse(window.isStatusBarContrastEnforced)
        assertEquals(Color.TRANSPARENT, window.navigationBarColor)
        assertEquals(Color.TRANSPARENT, window.statusBarColor)
        assertEquals(Color.WHITE, (window.decorView.background as ColorDrawable).color)
    }

    @Test
    fun `dark theme uses the dark window background`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

        activity.window.applyMainWindowBackground(isDark = true)

        assertEquals(
            Color.rgb(0x12, 0x12, 0x12),
            (activity.window.decorView.background as ColorDrawable).color
        )
        assertFalse(activity.window.isNavigationBarContrastEnforced)
    }

    @Test
    @Config(sdk = [28, 29, 31, 34, 35])
    fun `switching between light and dark repaints the window without laying it out again`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible().get()
        activity.enableNeriEdgeToEdge()
        val window = activity.window
        window.applyMainWindowBackground(isDark = false)
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        assertFalse("第一次装上底色的布局要先做完", window.decorView.isLayoutRequested)
        val background = window.decorView.background
        val relayouts = countWindowAttributeChanges(window)

        // 每次打开和关闭播放页都会这样切一遍
        for (playerVisible in listOf(true, false, true, false)) {
            window.applyMainWindowBackground(isDark = playerVisible)

            val expected = if (playerVisible) Color.rgb(0x12, 0x12, 0x12) else Color.WHITE
            assertSame(background, window.decorView.background)
            assertEquals(expected, (background as ColorDrawable).color)
        }

        assertEquals("换底色不能让系统重新布置整个窗口", 0, relayouts())
        assertFalse(window.decorView.isLayoutRequested)
    }

    @Test
    fun `changing one window's color leaves other windows with the same theme alone`() {
        val first = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        first.window.applyMainWindowBackground(isDark = false)
        val second = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        second.window.applyMainWindowBackground(isDark = false)

        first.window.applyMainWindowBackground(isDark = true)

        assertEquals(Color.WHITE, (second.window.decorView.background as ColorDrawable).color)
    }

    private fun countWindowAttributeChanges(window: Window): () -> Int {
        var changes = 0
        val original = window.callback
        window.callback = object : Window.Callback by original {
            override fun onWindowAttributesChanged(attrs: WindowManager.LayoutParams) {
                changes++
                original.onWindowAttributesChanged(attrs)
            }
        }
        return { changes }
    }

    @Test
    @Config(sdk = [35])
    fun `caption stays transparent across light dark light while preserving status and navigation appearance`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val window = activity.window
        val controller = checkNotNull(window.insetsController)
        val existingMask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        controller.setSystemBarsAppearance(WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS, existingMask)

        for (useLightIcons in listOf(false, true, false)) {
            window.applyMainWindowCaptionAppearance(useLightIcons)

            val appearance = controller.systemBarsAppearance
            assertTrue(appearance and WindowInsetsController.APPEARANCE_TRANSPARENT_CAPTION_BAR_BACKGROUND != 0)
            assertEquals(!useLightIcons, appearance and WindowInsetsController.APPEARANCE_LIGHT_CAPTION_BARS != 0)
            assertEquals(WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS, appearance and existingMask)
        }
    }

    @Test
    @Config(sdk = [28, 34])
    fun `caption appearance is inert before API 35 and preserves the window background and flags`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val window = activity.window
        val background = ColorDrawable(Color.MAGENTA)
        window.setBackgroundDrawable(background)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val flags = window.attributes.flags
        val controller = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            checkNotNull(window.insetsController).also {
                it.setSystemBarsAppearance(WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
            }
        } else null
        val appearance = controller?.systemBarsAppearance

        window.applyMainWindowCaptionAppearance(useLightSystemBarIcons = false)
        window.applyMainWindowCaptionAppearance(useLightSystemBarIcons = true)

        assertSame(background, window.decorView.background)
        assertEquals(flags, window.attributes.flags)
        assertEquals(appearance, controller?.systemBarsAppearance)
    }
}
