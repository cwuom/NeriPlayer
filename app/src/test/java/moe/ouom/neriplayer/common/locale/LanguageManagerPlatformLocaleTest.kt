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
import org.junit.Assert.assertTrue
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
    private var platformKeepsLocales = true
    private val localeManager = mock(LocaleManager::class.java).also { manager ->
        `when`(manager.applicationLocales).thenAnswer {
            platformReads.incrementAndGet()
            platformLocales.get()
        }
        doAnswer { call ->
            if (platformKeepsLocales) platformLocales.set(call.getArgument(0))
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
        saveLanguageOnly(Language.ENGLISH)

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
    fun `choosing system default in the system settings is kept`() {
        LanguageManager.setLanguage(context, Language.CHINESE)
        val changesBefore = LanguageManager.changes.value

        platformLocales.set(LocaleList.getEmptyLocaleList())
        LanguageManager.applyLanguage(context, refreshPlatformLocales = true)
        LanguageManager.init(context)

        assertEquals(Language.SYSTEM, LanguageManager.getCurrentLanguage(context))
        assertEquals(LocaleList.getEmptyLocaleList(), platformLocales.get())
        assertEquals(changesBefore + 1, LanguageManager.changes.value)
    }

    @Test
    fun `a language saved before the system knew about it is handed over`() {
        saveLanguageOnly(Language.CHINESE)

        LanguageManager.init(context)

        assertEquals(Language.CHINESE, LanguageManager.getCurrentLanguage(context))
        assertEquals(CHINESE, platformLocales.get())
    }

    @Test
    fun `a system that ignores app languages does not reset the choice`() {
        platformKeepsLocales = false
        LanguageManager.setLanguage(context, Language.CHINESE)

        repeat(2) { LanguageManager.init(context) }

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
        assertTrue(platformReads.get() > 0)
        assertEquals(CHINESE, platformLocales.get())

        LanguageManager.setLanguage(context, Language.SYSTEM)
        assertEquals(LocaleList.getEmptyLocaleList(), platformLocales.get())
        platformReads.set(0)
        LanguageManager.applyLanguage(context)
        assertEquals(0, platformReads.get())
    }

    private fun saveLanguageOnly(language: Language) {
        application.getSharedPreferences("language_settings", Context.MODE_PRIVATE).edit(commit = true) {
            putString("selected_language", language.code)
        }
    }

    private companion object {
        val CHINESE = LocaleList(Locale.forLanguageTag("zh"))
        val ENGLISH = LocaleList(Locale.forLanguageTag("en"))
        val FRENCH = LocaleList(Locale.FRENCH)
        val SWEDISH = LocaleList(Locale.forLanguageTag("sv"))
    }
}
