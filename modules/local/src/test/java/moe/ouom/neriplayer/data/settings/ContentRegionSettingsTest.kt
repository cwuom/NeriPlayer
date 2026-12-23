package moe.ouom.neriplayer.data.settings

import android.app.Application
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.common.locale.DeviceRegion
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.data.model.settings.home.ContentRegion
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ContentRegionSettingsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val originalLocale = Locale.getDefault()
    private val originalLanguage = LanguageManager.getCurrentLanguage(context)
    private val originalTimeZone = TimeZone.getDefault()

    @After
    fun restoreDevice() {
        TimeZone.setDefault(originalTimeZone)
        LanguageManager.setLanguage(context, originalLanguage)
        Locale.setDefault(originalLocale)
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun `app language does not change the detected region`() = withSettings { settings ->
        useDevice(sim = "us", timeZone = "America/New_York")
        LanguageManager.setLanguage(context, LanguageManager.Language.CHINESE)

        assertEquals(ContentRegion.AUTOMATIC, settings.contentRegionFlow.first())
        assertEquals(true, settings.internationalizationEnabledFlow.first())
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun `a mainland phone is domestic in every app language`() = withSettings { settings ->
        useDevice(sim = "cn", timeZone = "Asia/Shanghai")
        LanguageManager.setLanguage(context, LanguageManager.Language.ENGLISH)

        assertEquals(false, settings.internationalizationEnabledFlow.first())
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun `the chosen region wins until automatic is chosen again`() = withSettings { settings ->
        useDevice(sim = "cn", timeZone = "Asia/Shanghai")

        settings.setContentRegion(ContentRegion.INTERNATIONAL)
        assertEquals(ContentRegion.INTERNATIONAL, settings.contentRegionFlow.first())
        assertEquals(true, settings.internationalizationEnabledFlow.first())

        settings.setContentRegion(ContentRegion.AUTOMATIC)
        assertEquals(false, settings.internationalizationEnabledFlow.first())
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun `an upgrade keeps the home page existing users had`() = withSettings { settings ->
        useDevice(sim = "cn", timeZone = "Asia/Shanghai")
        settings.setStartupOnboardingCompleted(true)

        settings.keepContentRegionAfterUpgrade()
        assertEquals(ContentRegion.INTERNATIONAL, settings.contentRegionFlow.first())

        settings.setContentRegion(ContentRegion.AUTOMATIC)
        settings.keepContentRegionAfterUpgrade()
        assertEquals(ContentRegion.AUTOMATIC, settings.contentRegionFlow.first())
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun `settings from an older version keep their home page until automatic is chosen`() = withSettings { settings ->
        useDevice(sim = "cn", timeZone = "Asia/Shanghai")
        settings.setStartupOnboardingCompleted(true)

        assertEquals(true, settings.internationalizationEnabledFlow.first())

        settings.setContentRegion(ContentRegion.AUTOMATIC)
        assertEquals(false, settings.internationalizationEnabledFlow.first())
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun `a new install uses the detected region`() = withSettings { settings ->
        useDevice(sim = "cn", timeZone = "Asia/Shanghai")

        settings.keepContentRegionAfterUpgrade()
        settings.setStartupOnboardingCompleted(true)
        settings.keepContentRegionAfterUpgrade()

        assertEquals(ContentRegion.AUTOMATIC, settings.contentRegionFlow.first())
        assertEquals(false, settings.internationalizationEnabledFlow.first())
    }

    private fun withSettings(test: suspend (SettingsRepository) -> Unit) = runTest {
        IsolatedSettingsDataStore.withEmptySettings(context) { test(SettingsRepository(context)) }
    }

    private fun useDevice(sim: String, timeZone: String) {
        TimeZone.setDefault(TimeZone.getTimeZone(timeZone))
        val telephony = shadowOf(context.getSystemService(TelephonyManager::class.java))
        telephony.setSimCountryIso(sim)
        telephony.setNetworkCountryIso(sim)
        DeviceRegion.refresh(context)
    }
}
