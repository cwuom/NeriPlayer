package moe.ouom.neriplayer.core.startup.logging

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Intent
import android.net.NetworkCapabilities
import android.os.Looper
import android.os.PowerManager
import java.io.File
import moe.ouom.neriplayer.BuildConfig
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.ui.screen.debug.clearRuntimeLogs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowActivityManager
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
class ProcessDiagnosticsTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    @Test
    fun `every log file header identifies the build and the device`() {
        val header = buildDiagnosticHeader(app)

        assertTrue(header, header.contains("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_TYPE}) build=${BuildConfig.BUILD_UUID}"))
        assertTrue(header, header.contains("SDK 35"))
        assertTrue(header, header.contains("Memory: available="))
        assertTrue(header, header.contains("Power: powerSave=false"))
    }

    @Test
    fun `foreground changes are logged once for overlapping activities`() {
        AppLifecycleLogger.register(app)
        try {
            val first = Robolectric.buildActivity(Activity::class.java).setup()
            val second = Robolectric.buildActivity(Activity::class.java).setup()
            first.pause().stop()
            assertEquals(1, countOf("App entered foreground"))
            assertEquals(0, countOf("App entered background"))

            second.pause().stop().destroy()

            assertEquals(1, countOf("App entered background"))
            assertTrue(NPLogger.recentLogs(), countOf("destroyed, finishing=") >= 1)
        } finally {
            app.unregisterActivityLifecycleCallbacks(AppLifecycleLogger)
            app.unregisterComponentCallbacks(AppLifecycleLogger)
        }
    }

    @Test
    fun `the reason the last process died and power changes reach the log while enabled`() {
        addExit(ApplicationExitInfo.REASON_LOW_MEMORY, app.packageName, pid = 4321)
        addExit(ApplicationExitInfo.REASON_OTHER, "com.google.android.webview:sandboxed_process0", pid = 8765)
        val logger = SystemStateLogger(app)

        logger.setEnabled(true)
        sendPowerSaveChange()
        logger.setEnabled(false)
        sendPowerSaveChange()

        assertEquals(1, countOf("Previous exit: LOW_MEMORY"))
        assertEquals(1, countOf("pid=4321"))
        assertEquals(0, countOf("pid=8765"))
        assertEquals(1, countOf("POWER_SAVE_MODE_CHANGED: powerSave="))
    }

    @Test
    fun `network description keeps what decides whether requests can succeed`() {
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        shadowOf(capabilities).removeCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

        val description = describeNetwork(capabilities)

        assertTrue(description, description.startsWith("transport=WIFI+VPN, validated=false"))
        assertFalse(description, description.contains("OTHER"))
    }

    @Test
    fun `clearing from the log page also drops remembered entries`() {
        NPLogger.setFileLoggingEnabled(app, true)
        try {
            val older = File(checkNotNull(NPLogger.getLogDirectory(app)), "log_older.txt").apply { writeText("old file") }
            NPLogger.i("Unit", "entry before clearing")
            NPLogger.flush()

            assertEquals(2, clearRuntimeLogs(app))

            assertFalse(older.exists())
            assertEquals(0, countOf("entry before clearing"))
        } finally {
            NPLogger.setFileLoggingEnabled(app, false)
        }
    }

    private fun addExit(reason: Int, processName: String, pid: Int) =
        shadowOf(app.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
            ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                .setReason(reason)
                .setProcessName(processName)
                .setDescription("test exit")
                .setPid(pid)
                .build()
        )

    private fun sendPowerSaveChange() {
        app.sendBroadcast(Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun countOf(text: String): Int = NPLogger.recentLogs().lineSequence().count { it.contains(text) }
}
