package moe.ouom.neriplayer.util.platform

import android.app.Application
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 页面自己处理界面类型的变化，不会重建，所以要在开着的时候换过去 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-finger")
class AppInterfaceChangeTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var configuration by mutableStateOf(Configuration())
    private lateinit var shown: AppInterface

    @After
    fun forgetTheChoice() = DeviceInterface.choose(RuntimeEnvironment.getApplication(), InterfaceChoice.Auto)

    private fun open() {
        shadowOf(RuntimeEnvironment.getApplication().packageManager).setSystemFeature(PackageManager.FEATURE_TOUCHSCREEN, true)
        configuration = Configuration(RuntimeEnvironment.getApplication().resources.configuration)
        rule.setContent {
            CompositionLocalProvider(LocalConfiguration provides configuration) { shown = rememberAppInterface() }
        }
        rule.waitForIdle()
    }

    private fun switchTo(uiModeType: Int) {
        rule.runOnIdle {
            val system = RuntimeEnvironment.getApplication().resources.configuration
            system.uiMode = system.uiMode and Configuration.UI_MODE_TYPE_MASK.inv() or uiModeType
            configuration = Configuration(system)
        }
        rule.waitForIdle()
    }

    @Test
    fun theInterfaceFollowsTheSystemWhileItIsOpen() {
        open()
        assertEquals(AppInterface.Touch, shown)
        switchTo(Configuration.UI_MODE_TYPE_TELEVISION)
        assertEquals(AppInterface.Tv, shown)
        switchTo(Configuration.UI_MODE_TYPE_DESK)
        assertEquals(AppInterface.Touch, shown)
    }

    @Test
    fun aChosenInterfaceStays() {
        DeviceInterface.choose(RuntimeEnvironment.getApplication(), InterfaceChoice.Car)
        open()
        switchTo(Configuration.UI_MODE_TYPE_TELEVISION)
        assertEquals(AppInterface.Car, shown)
    }
}
