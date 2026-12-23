package moe.ouom.neriplayer.common.locale

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DeviceRegionTest {
    private val telephony = mock(TelephonyManager::class.java)
    private val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Application>()) {
        override fun getSystemService(name: String): Any? =
            if (name == Context.TELEPHONY_SERVICE) telephony else super.getSystemService(name)
    }

    @Test
    fun `a device without cellular hardware has no country instead of crashing`() {
        `when`(telephony.simCountryIso).thenThrow(UnsupportedOperationException())
        `when`(telephony.networkCountryIso).thenThrow(UnsupportedOperationException())

        val signals = DeviceRegion.read(context)

        assertEquals("", signals.simCountry)
        assertEquals("", signals.networkCountry)
    }

    @Test
    fun `one missing country does not hide the other`() {
        `when`(telephony.simCountryIso).thenReturn("cn")
        `when`(telephony.networkCountryIso).thenThrow(UnsupportedOperationException())

        assertEquals("cn", DeviceRegion.read(context).simCountry)
    }
}
