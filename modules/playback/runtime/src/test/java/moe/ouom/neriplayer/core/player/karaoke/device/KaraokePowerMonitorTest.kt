package moe.ouom.neriplayer.core.player.karaoke.device

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Answers
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KaraokePowerMonitorTest {
    private var denied = emptySet<String>()
    private var saver = false
    private var temperature = 0
    private val power = mock(PowerManager::class.java) { call ->
        when (call.method.name) {
            in denied -> throw IllegalStateException("unavailable")
            "isPowerSaveMode" -> saver
            "getCurrentThermalStatus" -> temperature
            else -> Answers.RETURNS_DEFAULTS.answer(call)
        }
    }
    private val context = mock(Context::class.java) { call ->
        when (call.method.name) {
            in denied -> throw SecurityException("denied")
            "getSystemService" -> power
            else -> Answers.RETURNS_DEFAULTS.answer(call)
        }
    }

    @Test
    fun `a failed broadcast registration still permits thermal events and independent cleanup`() {
        denied = setOf("registerReceiver")
        saver = true
        val monitor = KaraokePowerMonitor(context)
        monitor.setListening(true)
        monitor.setListening(true)
        val registration = mockingDetails(power).invocations.single { it.method.name == "addThermalStatusListener" }
        val listener = registration.getArgument<PowerManager.OnThermalStatusChangedListener>(0)
        listener.onThermalStatusChanged(3)
        assertEquals(KaraokePowerCondition(true, 3), monitor.condition.value)
        monitor.setListening(false)
        assertFalse(mockingDetails(context).invocations.any { it.method.name == "unregisterReceiver" })
        assertEquals(1, mockingDetails(power).invocations.count { it.method.name == "removeThermalStatusListener" })
    }

    @Test
    fun `unavailable thermal callbacks keep a working saver receiver and its latest thermal reading`() {
        denied = setOf("addThermalStatusListener")
        temperature = 3
        val monitor = KaraokePowerMonitor(context)
        monitor.setListening(true)
        val receiver = mockingDetails(context).invocations.single { it.method.name == "registerReceiver" }
            .getArgument<BroadcastReceiver>(0)
        denied = setOf("getCurrentThermalStatus")
        saver = true
        receiver.onReceive(context, Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        assertEquals(KaraokePowerCondition(true, 3), monitor.condition.value)
        monitor.setListening(false)
        assertEquals(1, mockingDetails(context).invocations.count { it.method.name == "unregisterReceiver" })
        assertFalse(mockingDetails(power).invocations.any { it.method.name == "removeThermalStatusListener" })
    }

    @Test
    fun `callbacks from a stopped session cannot change a later session even after cleanup errors`() {
        val monitor = KaraokePowerMonitor(context)
        monitor.setListening(true)
        val old = mockingDetails(power).invocations.single { it.method.name == "addThermalStatusListener" }
            .getArgument<PowerManager.OnThermalStatusChangedListener>(0)
        denied = setOf("unregisterReceiver", "removeThermalStatusListener")
        monitor.setListening(false)
        assertEquals(1, mockingDetails(power).invocations.count { it.method.name == "removeThermalStatusListener" })
        temperature = 3
        old.onThermalStatusChanged(3)
        assertEquals(KaraokePowerCondition(), monitor.condition.value)
        denied = emptySet()
        temperature = 0
        monitor.setListening(true)
        temperature = 2
        old.onThermalStatusChanged(2)
        assertEquals(KaraokePowerCondition(), monitor.condition.value)
        monitor.setListening(false)
    }

    @Test
    fun stoppingTheListenerIsNotEvidenceThatTheDeviceCooledDown() {
        val monitor = KaraokePowerMonitor(context)
        temperature = 2
        monitor.setListening(true)
        monitor.setListening(false)
        denied = setOf("getCurrentThermalStatus")
        monitor.setListening(true)
        assertEquals(2, monitor.condition.value.thermalStatus)
        monitor.setListening(false)
        denied = emptySet()
        temperature = 0
        monitor.setListening(true)
        assertEquals(0, monitor.condition.value.thermalStatus)
        monitor.setListening(false)
    }

    @Test
    fun `an unavailable service can be retried without restarting the app`() {
        denied = setOf("getSystemService")
        val monitor = KaraokePowerMonitor(context)
        monitor.setListening(true)
        denied = emptySet()
        saver = true
        monitor.setListening(true)
        assertTrue(monitor.condition.value.powerSave)
        monitor.setListening(false)
    }

    @Test
    fun `failure to read memory cannot crash initialization or imply unlimited free space`() {
        val manager = mock(ActivityManager::class.java) { call ->
            if (call.method.name == "getMemoryInfo") throw SecurityException("unavailable")
            Answers.RETURNS_DEFAULTS.answer(call)
        }
        val unavailable = mock(Context::class.java)
        `when`(unavailable.getSystemService(Context.ACTIVITY_SERVICE)).thenReturn(manager)
        assertEquals(0, readFreeMemoryMb(unavailable))
        assertFalse(adviseKaraoke(readKaraokeDeviceProfile(unavailable)).supported)
        assertEquals(0, readFreeMemoryMb(mock(Context::class.java)))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class KaraokeLegacyPowerMonitorTest {
    @Test
    fun `the minimum Android version reads saver state without thermal APIs`() {
        val power = mock(PowerManager::class.java)
        `when`(power.isPowerSaveMode).thenReturn(true)
        val context = mock(Context::class.java)
        `when`(context.getSystemService(Context.POWER_SERVICE)).thenReturn(power)
        val monitor = KaraokePowerMonitor(context)
        monitor.setListening(true)
        assertEquals(KaraokePowerCondition(true, 0), monitor.condition.value)
        monitor.setListening(false)
        assertEquals(KaraokePowerCondition(), monitor.condition.value)
    }
}
