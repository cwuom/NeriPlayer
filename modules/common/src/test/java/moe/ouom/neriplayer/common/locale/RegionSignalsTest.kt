package moe.ouom.neriplayer.common.locale

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class RegionSignalsTest {
    @Test
    fun `people living in mainland China are recognized without every signal`() {
        assertMainland(true, sim = "cn", network = "cn", locale = "zh-CN", timeZone = "Asia/Shanghai")
        assertMainland(true, sim = "cn", network = "cn", locale = "en-US", timeZone = "Asia/Shanghai")
        assertMainland(true, sim = "", network = "", locale = "zh-Hans-CN", timeZone = "Asia/Shanghai")
        assertMainland(true, sim = "", network = "", locale = "zh", timeZone = "UTC")
        assertMainland(true, sim = "", network = "", locale = "en-US", timeZone = "Asia/Urumqi")
    }

    @Test
    fun `a trip abroad does not change the region`() {
        assertMainland(true, sim = "cn", network = "jp", locale = "zh-CN", timeZone = "Asia/Tokyo")
        assertMainland(false, sim = "us", network = "cn", locale = "en-US", timeZone = "Asia/Shanghai")
        assertMainland(false, sim = "de", network = "cn", locale = "de-DE", timeZone = "Asia/Shanghai")
    }

    @Test
    fun `everyone else is international`() {
        assertMainland(false, sim = "us", network = "us", locale = "en-US", timeZone = "America/New_York")
        assertMainland(false, sim = "", network = "", locale = "en-US", timeZone = "UTC")
        assertMainland(false, sim = "tw", network = "tw", locale = "zh-TW", timeZone = "Asia/Taipei")
        assertMainland(false, sim = "hk", network = "hk", locale = "zh-Hant-HK", timeZone = "Asia/Hong_Kong")
        assertMainland(false, sim = "sg", network = "sg", locale = "zh-Hans-SG", timeZone = "Asia/Singapore")
        assertMainland(false, sim = "us", network = "us", locale = "zh-CN", timeZone = "America/Los_Angeles")
    }

    private fun assertMainland(expected: Boolean, sim: String, network: String, locale: String, timeZone: String) {
        val signals = RegionSignals(sim, network, Locale.forLanguageTag(locale), timeZone)
        assertEquals(signals.toString(), expected, signals.isMainlandChina)
    }
}
