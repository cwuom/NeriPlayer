package moe.ouom.neriplayer.lanltw.session

import android.app.Application
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Looper
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LanKeepAliveTest {
    private val keepAlive = LanKeepAlive(RuntimeEnvironment.getApplication())

    @After
    fun tearDown() = keepAlive.release()

    @Suppress("DEPRECATION")
    @Test
    fun `high perf is only requested where the platform still honours it off screen`() {
        assertEquals(WifiManager.WIFI_MODE_FULL_HIGH_PERF, lanWifiLockMode(Build.VERSION_CODES.P))
        assertEquals(WifiManager.WIFI_MODE_FULL_HIGH_PERF, lanWifiLockMode(Build.VERSION_CODES.TIRAMISU))
        assertEquals(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, lanWifiLockMode(Build.VERSION_CODES.UPSIDE_DOWN_CAKE))
        assertEquals(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, lanWifiLockMode(Build.VERSION_CODES.BAKLAVA))
    }

    @Test
    fun `wifi lock is released when the session stops renewing`() {
        keepAlive.acquire()
        assertTrue(keepAlive.wifiLockHeld)

        idleFor(LAN_KEEP_ALIVE_LEASE_MS - 1)
        assertTrue(keepAlive.wifiLockHeld)

        idleFor(1)
        assertFalse(keepAlive.wifiLockHeld)
    }

    @Test
    fun `renewing extends the wifi lease`() {
        keepAlive.acquire()
        idleFor(LAN_KEEP_ALIVE_LEASE_MS - 1)
        keepAlive.renew()

        idleFor(LAN_KEEP_ALIVE_LEASE_MS - 1)
        assertTrue(keepAlive.wifiLockHeld)

        idleFor(1)
        assertFalse(keepAlive.wifiLockHeld)
    }

    @Test
    fun `release drops the wifi lock and its pending expiry`() {
        keepAlive.acquire()
        keepAlive.release()
        assertFalse(keepAlive.wifiLockHeld)

        keepAlive.renew()
        idleFor(LAN_KEEP_ALIVE_LEASE_MS)
        assertFalse(keepAlive.wifiLockHeld)
    }

    private fun idleFor(millis: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
    }
}
