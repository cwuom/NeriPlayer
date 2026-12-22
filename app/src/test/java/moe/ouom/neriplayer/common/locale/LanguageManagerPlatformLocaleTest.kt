package moe.ouom.neriplayer.common.locale

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.content.ContextWrapper
import android.os.LocaleList
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import moe.ouom.neriplayer.common.locale.LanguageManager.Language
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-rUS")
class LanguageManagerPlatformLocaleTest {

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val originalLocale = Locale.getDefault()
    private val previousLanguage = LanguageManager.getCurrentLanguage(application)
    private val platformLocales = AtomicReference(LocaleList.getEmptyLocaleList())
    private val platformReads = AtomicInteger()
    private val localeManager = mock(LocaleManager::class.java).also { manager ->
        `when`(manager.applicationLocales).thenAnswer {
            platformReads.incrementAndGet()
            platformLocales.get()
        }
        doAnswer { call ->
            platformLocales.set(call.getArgument(0))
            null
        }.`when`(manager).setApplicationLocales(any(LocaleList::class.java))
    }
    private val context = object : ContextWrapper(application) {
        override fun getSystemService(name: String): Any? =
            if (name == LOCALE_SERVICE) localeManager else super.getSystemService(name)
    }

    @After
    fun restoreLanguage() {
        LanguageManager.setLanguage(context, previousLanguage)
        Locale.setDefault(originalLocale)
    }

    @Test
    fun `repeated localized context lookups do not read the platform locales again`() {
        LanguageManager.setLanguage(context, Language.CHINESE)
        platformReads.set(0)

        repeat(3) { LanguageManager.applyLanguage(context) }

        assertEquals(0, platformReads.get())
        assertEquals(CHINESE, platformLocales.get())
    }

    @Test
    fun `a different desired language still reaches the platform`() {
        LanguageManager.setLanguage(context, Language.CHINESE)
        application.getSharedPreferences("language_settings", Context.MODE_PRIVATE).edit(commit = true) {
            putString("selected_language", Language.ENGLISH.code)
        }

        LanguageManager.applyLanguage(context)
        assertEquals(ENGLISH, platformLocales.get())

        platformReads.set(0)
        LanguageManager.applyLanguage(context)
        assertEquals(0, platformReads.get())
    }

    @Test
    fun `a translated language picked in the system settings is kept`() {
        LanguageManager.setLanguage(context, Language.CHINESE)

        platformLocales.set(FRENCH)
        LanguageManager.applyLanguage(context, refreshPlatformLocales = true)
        assertEquals(Language.FRENCH, LanguageManager.getCurrentLanguage(context))
        assertEquals(FRENCH, platformLocales.get())

        platformLocales.set(CHINESE)
        LanguageManager.init(context)
        assertEquals(Language.CHINESE, LanguageManager.getCurrentLanguage(context))
    }

    @Test
    fun `a language without a translation is replaced where configuration changes arrive`() {
        LanguageManager.setLanguage(context, Language.CHINESE)

        platformLocales.set(SWEDISH)
        LanguageManager.applyLanguage(context, refreshPlatformLocales = true)
        assertEquals(CHINESE, platformLocales.get())

        platformLocales.set(SWEDISH)
        LanguageManager.init(context)
        assertEquals(CHINESE, platformLocales.get())
    }

    @Test
    fun `setting a language always consults the platform`() {
        LanguageManager.setLanguage(context, Language.CHINESE)
        platformLocales.set(FRENCH)
        platformReads.set(0)

        LanguageManager.setLanguage(context, Language.CHINESE)
        assertEquals(1, platformReads.get())
        assertEquals(CHINESE, platformLocales.get())

        LanguageManager.setLanguage(context, Language.SYSTEM)
        assertEquals(LocaleList.getEmptyLocaleList(), platformLocales.get())
        platformReads.set(0)
        LanguageManager.applyLanguage(context)
        assertEquals(0, platformReads.get())
    }

    private companion object {
        val CHINESE = LocaleList(Locale.forLanguageTag("zh"))
        val ENGLISH = LocaleList(Locale.forLanguageTag("en"))
        val FRENCH = LocaleList(Locale.FRENCH)
        val SWEDISH = LocaleList(Locale.forLanguageTag("sv"))
    }
}
