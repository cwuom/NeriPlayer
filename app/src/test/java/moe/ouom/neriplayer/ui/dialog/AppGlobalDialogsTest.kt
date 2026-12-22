package moe.ouom.neriplayer.ui.dialog

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.MobileDataDownloadInterruptionRequest
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w400dp-h900dp")
class AppGlobalDialogsTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val calls = mutableListOf<String>()

    private fun show(content: @Composable () -> Unit) {
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "885522", uiStyle = UiStyle.Clean, animateColors = false, content = content)
        }
        rule.mainClock.advanceTimeBy(500L)
    }

    private fun top(label: Int) = rule.onNodeWithText(context.getString(label)).fetchSemanticsNode().boundsInRoot.top

    @Test
    fun `waiting for wifi stands above the two other download choices`() {
        show {
            MobileDataDownloadInterruptionDialog(
                MobileDataDownloadInterruptionRequest(id = 1L, networkType = TrafficNetworkType.MOBILE, taskCount = 3),
                onContinue = { calls += "continue" },
                onWaitWifi = { calls += "wait" },
                onCancelAll = { calls += "cancel" }
            )
        }
        val labels = listOf(
            CoreCommonR.string.mobile_data_download_wait_wifi,
            CoreCommonR.string.traffic_risk_download_confirm,
            CoreCommonR.string.mobile_data_download_cancel_all
        )
        assertEquals(top(labels[1]), top(labels[2]), 1f)
        assertEquals(true, top(labels[0]) < top(labels[1]))
        labels.forEach { rule.onNodeWithText(context.getString(it)).performClick() }
        assertEquals(listOf("wait", "continue", "cancel"), calls)
    }

    @Test
    fun `background permission offers both settings pages and both answers`() {
        showPermission(batteryAllowed = false)
        listOf(
            CoreCommonR.string.settings_usb_exclusive_background_permission_battery,
            CoreCommonR.string.settings_usb_exclusive_background_permission_app_settings,
            CoreCommonR.string.settings_usb_exclusive_background_permission_never,
            CoreCommonR.string.settings_usb_exclusive_background_permission_later
        ).forEach { rule.onNodeWithText(context.getString(it)).performClick() }
        assertEquals(listOf("battery", "app", "never", "later"), calls)
    }

    @Test
    fun `the battery entry disappears once the system allows it`() {
        showPermission(batteryAllowed = true)
        rule.onNodeWithText(context.getString(CoreCommonR.string.settings_usb_exclusive_background_permission_battery))
            .assertDoesNotExist()
    }

    private fun showPermission(batteryAllowed: Boolean) = show {
        UsbExclusiveBackgroundPermissionDialog(
            batteryOptimizationAllowed = batteryAllowed,
            onRequestBatteryOptimization = { calls += "battery" },
            onOpenAppSettings = { calls += "app" },
            onNeverShowAgain = { calls += "never" },
            onDismiss = { calls += "later" }
        )
    }
}
