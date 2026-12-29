package moe.ouom.neriplayer.util.platform

import moe.ouom.neriplayer.common.locale.LanguageManager

import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import moe.ouom.neriplayer.BuildConfig
import moe.ouom.neriplayer.common.R as CoreCommonR
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import moe.ouom.neriplayer.R as AppR

@RunWith(AndroidJUnit4::class)
class LauncherLocaleResourceTest {

    @Test
    fun chinesePrimaryLocaleDoesNotUseEnglishForLauncherResources() {
        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = Configuration(baseContext.resources.configuration).apply {
            setLocales(LocaleList(Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH))
        }
        val resources = baseContext.createConfigurationContext(configuration).resources

        val expectedAppName = if (BuildConfig.DEBUG) "音理音理! DEBUG" else "音理音理!"
        assertEquals(expectedAppName, resources.getString(CoreCommonR.string.app_name))
        assertEquals(
            "继续播放",
            resources.getString(AppR.string.launcher_shortcut_continue_short)
        )
        assertEquals(
            "打开探索",
            resources.getString(AppR.string.launcher_shortcut_explore_long)
        )
        assertEquals(
            "媒体库",
            resources.getString(AppR.string.launcher_shortcut_library_short)
        )
    }

    @Test
    fun englishPrimaryLocaleUsesTheBuildVariantLauncherName() {
        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = Configuration(baseContext.resources.configuration).apply {
            setLocales(LocaleList(Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE))
        }
        val resources = baseContext.createConfigurationContext(configuration).resources

        val expectedAppName = if (BuildConfig.DEBUG) "NeriPlayer DEBUG" else "NeriPlayer"
        assertEquals(expectedAppName, resources.getString(CoreCommonR.string.app_name))
    }

    @Test
    fun otherLocalesKeepTheBuildVariantLauncherMarker() {
        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
        // 德语有翻译，阿拉伯语没有
        for (locale in listOf(Locale.GERMAN, Locale.forLanguageTag("ar"))) {
            val configuration = Configuration(baseContext.resources.configuration).apply {
                setLocales(LocaleList(locale))
            }
            val resources = baseContext.createConfigurationContext(configuration).resources

            assertEquals(BuildConfig.DEBUG, resources.getString(CoreCommonR.string.app_name).endsWith(" DEBUG"))
        }
    }

    @Test
    fun manualLanguageSelectionUpdatesThePlatformApplicationLocale() {
        assumeTrue("系统从 Android 13 起才有应用语言", Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val localeManager = context.getSystemService(android.app.LocaleManager::class.java)
        val previousLanguage = LanguageManager.getCurrentLanguage(context)
        val previousLocales = localeManager.applicationLocales
        try {
            LanguageManager.setLanguage(context, LanguageManager.Language.ENGLISH)
            assertEquals(LocaleList(Locale.ENGLISH), localeManager.applicationLocales)

            LanguageManager.setLanguage(context, LanguageManager.Language.CHINESE)
            assertEquals(LocaleList(Locale.forLanguageTag("zh")), localeManager.applicationLocales)

            LanguageManager.setLanguage(context, LanguageManager.Language.SYSTEM)
            assertEquals(LocaleList.getEmptyLocaleList(), localeManager.applicationLocales)
        } finally {
            LanguageManager.setLanguage(context, previousLanguage)
            localeManager.applicationLocales = previousLocales
        }
    }
}
