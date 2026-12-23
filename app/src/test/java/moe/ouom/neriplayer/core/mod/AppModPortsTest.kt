package moe.ouom.neriplayer.core.mod

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.net.InetAddress
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class AppModPortsTest {
    @Test
    fun addressesOutsideTheLocalNetworkAreNotLan() {
        val ports = AppModPorts(ApplicationProvider.getApplicationContext())
        for (address in listOf("127.0.0.1", "203.0.113.7")) assertFalse(address, ports.isLan(InetAddress.getByName(address)))
    }
}
