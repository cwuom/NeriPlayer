package moe.ouom.neriplayer.activity

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import moe.ouom.neriplayer.testutil.assumeComposeHostAvailable
import moe.ouom.neriplayer.util.platform.DeviceInterface
import moe.ouom.neriplayer.util.platform.InterfaceChoice
import moe.ouom.neriplayer.util.platform.usesPhonePortraitLock
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivityInterfaceChoiceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun aPhoneTurnsWithTheChosenInterfaceWhileTheAppStaysOpen() {
        assumeComposeHostAvailable()
        val saved = DeviceInterface.chosen(context)
        choose(InterfaceChoice.Auto)
        try {
            // 换过应用图标的设备上 MainActivity 这个入口是关着的
            ActivityScenario.launch<MainActivity>(Intent(context, AppHostActivity::class.java)).use { scenario ->
                var phone = false
                scenario.onActivity { phone = it.usesPhonePortraitLock() }
                assumeTrue("只有手机锁定竖屏", phone)
                val orientations = listOf(
                    InterfaceChoice.Tv to ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
                    InterfaceChoice.Car to ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR,
                    InterfaceChoice.Touch to ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                )
                for ((choice, expected) in orientations) {
                    choose(choice)
                    assertEquals("$choice", expected, awaitOrientation(scenario, expected))
                }
            }
        } finally {
            choose(saved)
        }
    }

    private fun choose(choice: InterfaceChoice) =
        InstrumentationRegistry.getInstrumentation().runOnMainSync { DeviceInterface.choose(context, choice) }

    private fun awaitOrientation(scenario: ActivityScenario<MainActivity>, expected: Int): Int {
        val deadline = SystemClock.uptimeMillis() + 5_000L
        var current = Int.MIN_VALUE
        while (current != expected && SystemClock.uptimeMillis() < deadline) {
            scenario.onActivity { current = it.requestedOrientation }
            if (current != expected) SystemClock.sleep(50L)
        }
        return current
    }
}
