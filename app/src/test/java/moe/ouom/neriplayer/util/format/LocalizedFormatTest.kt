package moe.ouom.neriplayer.util.format

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Locale
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [32], application = Application::class)
class LocalizedFormatTest {
    private val originalLocale = Locale.getDefault()
    private val originalTimeZone = TimeZone.getDefault()

    @After
    fun restoreDefaults() {
        Locale.setDefault(originalLocale)
        TimeZone.setDefault(originalTimeZone)
    }

    @Test
    fun `play counts use the units of the language`() {
        val expected = mapOf(
            "en" to listOf("500", "2.5K", "99K", "3M", "1.2B"),
            "zh" to listOf("500", "2500", "9.9万", "300万", "12亿"),
            "zh-Hant" to listOf("500", "2500", "9.9萬", "300萬", "12億"),
            "ja" to listOf("500", "2500", "9.9万", "300万", "12億"),
            "ko" to listOf("500", "2.5천", "9.9만", "300만", "12억")
        )

        assertEquals(expected, expected.mapValues { (tag, _) -> counts(tag) })
    }

    @Test
    fun `play counts are never rounded up`() {
        assertEquals("9999", formatPlayCount(contextFor("zh"), 9_999))
        assertEquals("999.9K", formatPlayCount(contextFor("en"), 999_999))
    }

    @Test
    fun `dates follow the order of the language`() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val timestamp = 1_766_448_000_000L

        assertEquals("12/23/2025", dateIn("en-US", timestamp))
        assertEquals("23/12/2025", dateIn("en-GB", timestamp))
        assertEquals("23.12.2025", dateIn("de", timestamp))
        assertEquals("2025/12/23", dateIn("ja", timestamp))
    }

    private fun counts(tag: String): List<String> {
        val context = contextFor(tag)
        return listOf(500L, 2_500L, 99_000L, 3_000_000L, 1_200_000_000L).map { formatPlayCount(context, it) }
    }

    private fun dateIn(tag: String, timestamp: Long): String {
        Locale.setDefault(Locale.forLanguageTag(tag))
        return formatDate(timestamp)
    }

    private fun contextFor(tag: String): Context {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val configuration = Configuration(application.resources.configuration)
        configuration.setLocale(Locale.forLanguageTag(tag))
        return application.createConfigurationContext(configuration)
    }
}
